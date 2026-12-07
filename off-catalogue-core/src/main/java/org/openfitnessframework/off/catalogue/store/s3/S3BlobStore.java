package org.openfitnessframework.off.catalogue.store.s3;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.store.BlobNotFoundException;
import org.openfitnessframework.off.catalogue.store.BlobStore;
import org.openfitnessframework.off.catalogue.store.BlobStoreUnavailableException;
import org.openfitnessframework.off.catalogue.store.Sha256;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.DeleteMarkerEntry;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectVersion;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * Blob store on an S3-compatible object store. Write-once through a conditional put ({@code
 * If-None-Match: *}). The client is created on first use, so the catalogue starts while the store
 * is unreachable. Every failure to use the store becomes a {@link BlobStoreUnavailableException}
 * with a cause that never contains a credential.
 */
public final class S3BlobStore implements BlobStore, AutoCloseable {

  private static final Set<String> CONFIGURATION_ERRORS =
      Set.of(
          "accessdenied",
          "invalidaccesskeyid",
          "signaturedoesnotmatch",
          "nosuchbucket",
          "invalidbucketname",
          "allaccessdisabled",
          "accountproblem",
          "invalidtoken",
          "expiredtoken",
          "authorizationheadermalformed");

  /**
   * Key of the health probe: inside the store's key space (a policy that allows writes only there
   * still passes) but a digest nobody can produce, so it never names a real object.
   */
  static final String PROBE_KEY = "sha256/" + "0".repeat(64);

  private static final byte[] PROBE_BODY = "ofc health probe".getBytes(StandardCharsets.US_ASCII);

  /** The MD5 of other bytes than the body: S3 refuses the upload with BadDigest. */
  private static final String PROBE_WRONG_MD5 =
      md5Base64("not the probe".getBytes(StandardCharsets.US_ASCII));

  /** An ETag no object has: S3 refuses the upload because the condition fails. */
  private static final String PROBE_ETAG = "\"ofc-health-probe-never-matches\"";

  private final S3Settings settings;
  private @Nullable S3Client client;

  /**
   * Creates the store without connecting.
   *
   * @param settings connection settings
   */
  public S3BlobStore(S3Settings settings) {
    this.settings = settings;
  }

  private synchronized S3Client client() {
    S3Client existing = client;
    if (existing != null) {
      return existing;
    }
    S3ClientBuilder builder =
        S3Client.builder()
            .region(Region.of(settings.region()))
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(settings.accessKeyId(), settings.secretAccessKey())))
            .forcePathStyle(settings.pathStyle())
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .overrideConfiguration(o -> o.retryStrategy(r -> r.maxAttempts(2)))
            .httpClientBuilder(
                UrlConnectionHttpClient.builder()
                    .connectionTimeout(settings.connectTimeout())
                    .socketTimeout(settings.readTimeout()));
    String endpoint = settings.endpoint();
    if (endpoint != null) {
      builder.endpointOverride(URI.create(endpoint));
    }
    S3Client created = builder.build();
    client = created;
    return created;
  }

  @Override
  public PutOutcome put(Sha256 digest, Path source, long size) {
    PutObjectRequest request =
        PutObjectRequest.builder()
            .bucket(settings.bucket())
            .key(digest.blobKey())
            .contentLength(size)
            .contentType("application/octet-stream")
            // A bucket with object lock refuses uploads without it (PROJ-12)
            .contentMD5(md5Base64(source))
            .ifNoneMatch("*")
            .build();
    try {
      client().putObject(request, RequestBody.fromFile(source));
      return PutOutcome.CREATED;
    } catch (AwsServiceException e) {
      if (e.statusCode() == 412) {
        return PutOutcome.ALREADY_EXISTS;
      }
      if (e.statusCode() == 409 && exists(digest)) {
        // A concurrent conditional put of the same key won the race
        return PutOutcome.ALREADY_EXISTS;
      }
      throw unavailable(e);
    } catch (SdkException e) {
      throw unavailable(e);
    }
  }

  /**
   * Deletes every version and delete marker of the key, bypassing governance-mode retention (the
   * credential needs {@code s3:ListBucketVersions}, {@code s3:DeleteObjectVersion} and {@code
   * s3:BypassGovernanceRetention}); in a bucket without versioning, the one object. Checks at the
   * end that no version is left.
   */
  @Override
  public void delete(Sha256 digest) {
    String key = digest.blobKey();
    try {
      for (int round = 0; ; round++) {
        List<String> versions;
        try {
          versions = versionsOf(key);
        } catch (AwsServiceException e) {
          if (e.statusCode() != 501) {
            throw e;
          }
          // A store without version listing: the one object
          client().deleteObject(b -> b.bucket(settings.bucket()).key(key));
          return;
        }
        if (versions.isEmpty()) {
          // Nothing left; a delete without version id would only add a delete marker
          return;
        }
        if (round == MAX_DELETE_ROUNDS) {
          throw new BlobStoreUnavailableException(
              "S3 still lists versions of the object after deleting them", true, null);
        }
        for (String versionId : versions) {
          client()
              .deleteObject(b ->
                  b.bucket(settings.bucket())
                      .key(key)
                      .versionId(versionId)
                      .bypassGovernanceRetention(true));
        }
      }
    } catch (SdkException e) {
      throw unavailable(e);
    }
  }

  /** The most passes of {@link #delete}: a put racing the deletion can add a version once. */
  private static final int MAX_DELETE_ROUNDS = 3;

  /** The version ids of every version and delete marker of exactly this key. */
  private List<String> versionsOf(String key) {
    List<String> ids = new ArrayList<>();
    String keyMarker = null;
    String versionMarker = null;
    while (true) {
      String km = keyMarker;
      String vm = versionMarker;
      ListObjectVersionsResponse page =
          client()
              .listObjectVersions(b -> {
                b.bucket(settings.bucket()).prefix(key);
                if (km != null) {
                  b.keyMarker(km);
                }
                if (vm != null) {
                  b.versionIdMarker(vm);
                }
              });
      for (ObjectVersion version : page.versions()) {
        if (key.equals(version.key())) {
          ids.add(version.versionId() == null ? "null" : version.versionId());
        }
      }
      for (DeleteMarkerEntry marker : page.deleteMarkers()) {
        if (key.equals(marker.key())) {
          ids.add(marker.versionId() == null ? "null" : marker.versionId());
        }
      }
      if (!Boolean.TRUE.equals(page.isTruncated())) {
        return ids;
      }
      keyMarker = page.nextKeyMarker();
      versionMarker = page.nextVersionIdMarker();
    }
  }

  @Override
  public InputStream open(Sha256 digest) {
    try {
      ResponseInputStream<GetObjectResponse> stream =
          client().getObject(b -> b.bucket(settings.bucket()).key(digest.blobKey()));
      return new AbortOnEarlyClose(stream);
    } catch (NoSuchKeyException e) {
      throw new BlobNotFoundException(digest);
    } catch (AwsServiceException e) {
      if (e.statusCode() == 404 && !isNoSuchBucket(e)) {
        throw new BlobNotFoundException(digest);
      }
      throw unavailable(e);
    } catch (SdkException e) {
      throw unavailable(e);
    }
  }

  @Override
  public boolean exists(Sha256 digest) {
    try {
      client()
          .headObject(
              HeadObjectRequest.builder().bucket(settings.bucket()).key(digest.blobKey()).build());
      return true;
    } catch (AwsServiceException e) {
      if (e.statusCode() == 404 && !isNoSuchBucket(e)) {
        // A HEAD answer has no body: tell a missing object from a missing bucket
        checkBucket();
        return false;
      }
      throw unavailable(e);
    } catch (SdkException e) {
      throw unavailable(e);
    }
  }

  private void checkBucket() {
    try {
      client().headBucket(b -> b.bucket(settings.bucket()));
    } catch (AwsServiceException e) {
      if (e.statusCode() == 404) {
        throw new BlobStoreUnavailableException("S3 error NoSuchBucket (HTTP 404)", true, null);
      }
      throw unavailable(e);
    }
  }

  /**
   * Proves that the bucket is reachable and accepts writes from these credentials without storing
   * anything: a PUT to a key nobody can produce, with a {@code Content-MD5} that does not match the
   * body and an {@code If-Match} on an ETag that does not exist. S3 checks the credentials, the
   * bucket and the write permission before it reads the body or evaluates the condition; so a
   * refusal for the digest or the condition means "writable", and nothing is ever stored, also with
   * object lock (which requires a {@code Content-MD5} on every upload).
   */
  @Override
  public void checkAccess() {
    PutObjectRequest request =
        PutObjectRequest.builder()
            .bucket(settings.bucket())
            .key(PROBE_KEY)
            .contentLength((long) PROBE_BODY.length)
            .contentType("application/octet-stream")
            .contentMD5(PROBE_WRONG_MD5)
            .ifMatch(PROBE_ETAG)
            .build();
    try {
      client().putObject(request, RequestBody.fromBytes(PROBE_BODY));
    } catch (AwsServiceException e) {
      if (refusedAfterAccessCheck(e)) {
        return;
      }
      throw unavailable(e);
    } catch (SdkException e) {
      throw unavailable(e);
    }
    // Stored despite both conditions: the store does not check them
    throw new BlobStoreUnavailableException(
        "S3 stored the health probe: the store ignores Content-MD5 and If-Match", true, null);
  }

  /** The refusals S3 gives only after it has accepted the credentials and the write permission. */
  static boolean refusedAfterAccessCheck(AwsServiceException e) {
    String code = errorCode(e);
    return switch (e.statusCode()) {
      case 400 -> "baddigest".equals(code);
      case 412 -> true;
      case 404 -> "nosuchkey".equals(code);
      default -> false;
    };
  }

  @Override
  public String kind() {
    return "s3";
  }

  @Override
  public synchronized void close() {
    S3Client existing = client;
    if (existing != null) {
      existing.close();
      client = null;
    }
  }

  /** The base64 MD5 of a file, for {@code Content-MD5}. */
  private static String md5Base64(Path file) {
    try (InputStream in = Files.newInputStream(file)) {
      MessageDigest md = MessageDigest.getInstance("MD5");
      byte[] buffer = new byte[64 * 1024];
      int n;
      while ((n = in.read(buffer)) >= 0) {
        md.update(buffer, 0, n);
      }
      return Base64.getEncoder().encodeToString(md.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("MD5 is not available", e);
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static String md5Base64(byte[] bytes) {
    try {
      return Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("MD5 is not available", e);
    }
  }

  private static boolean isNoSuchBucket(AwsServiceException e) {
    return "nosuchbucket".equals(errorCode(e));
  }

  private static String errorCode(AwsServiceException e) {
    var details = e.awsErrorDetails();
    String code = details == null ? null : details.errorCode();
    return code == null ? "" : code.toLowerCase(Locale.ROOT);
  }

  /** Classifies a failure. Only the S3 error code and status are kept, never a message. */
  static BlobStoreUnavailableException unavailable(SdkException e) {
    if (e instanceof AwsServiceException service) {
      var details = service.awsErrorDetails();
      String code = details == null ? null : details.errorCode();
      String cause =
          "S3 error " + (code == null ? "unknown" : code) + " (HTTP " + service.statusCode() + ")";
      boolean configuration =
          CONFIGURATION_ERRORS.contains(errorCode(service))
              || service.statusCode() == 401
              || service.statusCode() == 403;
      return new BlobStoreUnavailableException(cause, configuration, null);
    }
    return new BlobStoreUnavailableException(
        "S3 not reachable or no answer in time (" + rootCause(e).getClass().getSimpleName() + ")",
        false,
        null);
  }

  private static Throwable rootCause(Throwable e) {
    Throwable current = e;
    for (int depth = 0; depth < 10; depth++) {
      Throwable cause = current.getCause();
      if (cause == null) {
        break;
      }
      current = cause;
    }
    return current;
  }

  /**
   * Closing before the end aborts the connection instead of reading the rest of a possibly large
   * object; read failures become {@link BlobStoreUnavailableException}s only at open time.
   */
  private static final class AbortOnEarlyClose extends FilterInputStream {

    private final ResponseInputStream<GetObjectResponse> response;
    private boolean ended;

    AbortOnEarlyClose(ResponseInputStream<GetObjectResponse> response) {
      super(response);
      this.response = response;
    }

    @Override
    public int read() throws IOException {
      int b = super.read();
      if (b < 0) {
        ended = true;
      }
      return b;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int n = super.read(buffer, offset, length);
      if (n < 0) {
        ended = true;
      }
      return n;
    }

    @Override
    public void close() throws IOException {
      if (!ended) {
        response.abort();
      }
      super.close();
    }
  }
}
