package org.openfitnessframework.off.catalogue.store;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Blob store in a content-addressed directory: {@code <dir>/sha256/<hex>}. Bytes are written to a
 * temporary file in {@code <dir>/tmp} and then hard-linked to the final name, which fails if the
 * name exists; so a final name only ever holds complete bytes and is never replaced.
 */
public final class FileBlobStore implements BlobStore {

  private static final byte[] PROBE = {'o', 'f', 'c'};

  private final Path objects;
  private final Path staging;

  /**
   * Creates the store and its directories.
   *
   * @param root the store directory
   * @throws UncheckedIOException if the directories cannot be created
   */
  public FileBlobStore(Path root) {
    this.objects = root.resolve("sha256");
    this.staging = root.resolve("tmp");
    try {
      Files.createDirectories(objects);
      Files.createDirectories(staging);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot create the blob directory.", e);
    }
  }

  private Path path(Sha256 digest) {
    return objects.resolve(digest.hex());
  }

  @Override
  public PutOutcome put(Sha256 digest, Path source, long size) {
    if (Files.exists(path(digest))) {
      return PutOutcome.ALREADY_EXISTS;
    }
    try (InputStream in = Files.newInputStream(source)) {
      return write(digest, in);
    } catch (IOException e) {
      throw new BlobStoreUnavailableException("File blob store I/O error", false, e);
    }
  }

  /**
   * Writes a stream under its digest: complete bytes in a temporary file first, then the final
   * name. If the stream fails, the temporary file is removed and the final name never appears.
   *
   * @param digest the digest of the stream's content
   * @param in the content
   * @return whether the object was written
   * @throws IOException if reading or writing fails
   */
  PutOutcome write(Sha256 digest, InputStream in) throws IOException {
    Path temp = Files.createTempFile(staging, digest.hex(), ".part");
    try {
      try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE);
          OutputStream out = Channels.newOutputStream(channel)) {
        in.transferTo(out);
        out.flush();
        channel.force(true);
      }
      return link(temp, path(digest));
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  private static PutOutcome link(Path temp, Path target) throws IOException {
    try {
      Files.createLink(target, temp);
      return PutOutcome.CREATED;
    } catch (FileAlreadyExistsException e) {
      return PutOutcome.ALREADY_EXISTS;
    } catch (UnsupportedOperationException e) {
      // Filesystems without hard links: an atomic rename, only if the name is still free
      if (Files.exists(target)) {
        return PutOutcome.ALREADY_EXISTS;
      }
      Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
      return PutOutcome.CREATED;
    }
  }

  @Override
  public InputStream open(Sha256 digest) {
    try {
      return Files.newInputStream(path(digest));
    } catch (NoSuchFileException e) {
      throw new BlobNotFoundException(digest);
    } catch (IOException e) {
      throw new BlobStoreUnavailableException("File blob store I/O error", false, e);
    }
  }

  @Override
  public boolean exists(Sha256 digest) {
    if (!Files.isDirectory(objects)) {
      throw new BlobStoreUnavailableException("File blob store directory missing", true, null);
    }
    return Files.isRegularFile(path(digest));
  }

  @Override
  public void delete(Sha256 digest) {
    if (!Files.isDirectory(objects)) {
      throw new BlobStoreUnavailableException("File blob store directory missing", true, null);
    }
    try {
      Files.deleteIfExists(path(digest));
    } catch (IOException e) {
      throw new BlobStoreUnavailableException("File blob store I/O error", false, e);
    }
  }

  /**
   * Lists the object directory, writes and reads a small probe file in the staging directory and
   * links it into the object directory the way {@link #put} does, under a name no digest can have
   * (not 64 hex characters); both files are deleted again. A final name is never touched.
   */
  @Override
  public void checkAccess() {
    if (!Files.isDirectory(objects) || !Files.isDirectory(staging)) {
      throw new BlobStoreUnavailableException("File blob store directory missing", true, null);
    }
    try (DirectoryStream<Path> listing = Files.newDirectoryStream(objects)) {
      // Opening the listing is the read check; nothing is read from it
      var unused = listing.iterator().hasNext();
    } catch (IOException | DirectoryIteratorException e) {
      throw new BlobStoreUnavailableException("File blob store directory not readable", true, e);
    }
    Path probe = null;
    try {
      probe = Files.createTempFile(staging, "health", ".probe");
      Files.write(probe, PROBE);
      if (!Arrays.equals(Files.readAllBytes(probe), PROBE)) {
        throw new BlobStoreUnavailableException(
            "File blob store read back other bytes", false, null);
      }
    } catch (IOException e) {
      deleteQuietly(probe);
      throw new BlobStoreUnavailableException("File blob store directory not writable", true, e);
    }
    // The probe's name ("health…probe") can never be a digest's name
    Path linked = objects.resolve(probe.getFileName());
    try {
      linkProbe(probe, linked);
    } catch (IOException e) {
      throw new BlobStoreUnavailableException(
          "File blob store object directory not writable", true, e);
    } finally {
      deleteQuietly(probe);
      deleteQuietly(linked);
    }
  }

  private static void linkProbe(Path probe, Path linked) throws IOException {
    try {
      Files.createLink(linked, probe);
    } catch (UnsupportedOperationException e) {
      // Same fallback as link(): an atomic rename
      Files.move(probe, linked, StandardCopyOption.ATOMIC_MOVE);
    }
  }

  private static void deleteQuietly(@Nullable Path file) {
    if (file == null) {
      return;
    }
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      // Left behind under a name that is never a digest; the next check tries again
    }
  }

  @Override
  public String kind() {
    return "file";
  }
}
