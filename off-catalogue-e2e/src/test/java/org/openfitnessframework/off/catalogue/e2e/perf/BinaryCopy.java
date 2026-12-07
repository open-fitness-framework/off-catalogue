package org.openfitnessframework.off.catalogue.e2e.perf;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * Rows in PostgreSQL's binary {@code COPY} format: a field count per row, then each field as its
 * length and bytes ({@code -1} for null). Text as UTF-8, {@code timestamptz} as microseconds since
 * 2000-01-01 UTC, {@code integer} and {@code bigint} big-endian, {@code bytea} raw.
 */
final class BinaryCopy {

  /** The header of a binary COPY stream: signature, flags, header extension length. */
  static final byte[] HEADER = {
    'P', 'G', 'C', 'O', 'P', 'Y', '\n', (byte) 0xff, '\r', '\n', 0, 0, 0, 0, 0, 0, 0, 0, 0
  };

  /** The trailer: a field count of -1. */
  static final byte[] TRAILER = {(byte) 0xff, (byte) 0xff};

  private static final Instant POSTGRES_EPOCH = Instant.parse("2000-01-01T00:00:00Z");

  private final Buffer out = new Buffer();
  private int rows;

  /** A byte buffer whose array is handed over without a copy. */
  private static final class Buffer extends ByteArrayOutputStream {
    Buffer() {
      super(1 << 20);
    }

    byte[] take() {
      byte[] bytes = toByteArray();
      reset();
      return bytes;
    }
  }

  /** Starts a row of {@code fields} fields. */
  BinaryCopy row(int fields) {
    rows++;
    out.write(fields >>> 8);
    out.write(fields);
    return this;
  }

  private void int32(int value) {
    out.write(value >>> 24);
    out.write(value >>> 16);
    out.write(value >>> 8);
    out.write(value);
  }

  private void int64(long value) {
    int32((int) (value >>> 32));
    int32((int) value);
  }

  BinaryCopy nul() {
    int32(-1);
    return this;
  }

  BinaryCopy text(@Nullable String value) {
    if (value == null) {
      return nul();
    }
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    int32(bytes.length);
    out.write(bytes, 0, bytes.length);
    return this;
  }

  BinaryCopy bytea(byte[] value) {
    int32(value.length);
    out.write(value, 0, value.length);
    return this;
  }

  BinaryCopy int4(int value) {
    int32(4);
    int32(value);
    return this;
  }

  BinaryCopy int8(long value) {
    int32(8);
    int64(value);
    return this;
  }

  BinaryCopy time(@Nullable Instant value) {
    if (value == null) {
      return nul();
    }
    int32(8);
    Duration since = Duration.between(POSTGRES_EPOCH, value);
    int64(since.getSeconds() * 1_000_000L + since.getNano() / 1_000L);
    return this;
  }

  int size() {
    return out.size();
  }

  int rows() {
    return rows;
  }

  /** The bytes written so far; the buffer is empty afterwards. */
  byte[] take() {
    return out.take();
  }
}
