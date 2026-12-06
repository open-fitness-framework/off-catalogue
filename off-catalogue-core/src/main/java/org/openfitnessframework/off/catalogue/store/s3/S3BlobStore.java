package org.openfitnessframework.off.catalogue.store.s3;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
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
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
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
