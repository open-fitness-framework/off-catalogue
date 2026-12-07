package org.openfitnessframework.off.catalogue.search;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.index.IndexedStatement;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * The filters of a report search (PROJ-8 AC-5 to AC-9, AC-14); every given filter must hold (AND),
 * none lists all reports. Values are compared exactly. The combinations the spec refuses are
 * refused here too: {@code digestKind} without {@code digest}, {@code definitionDigest} or {@code
 * parameters} without {@code definition}, one half of a profile reference, a profile together with
 * a statement list.
 *
 * @param assetId the subject's {@code assetId}, or null
 * @param representationId the subject's {@code representationId}, or null
 * @param snapshotId the subject's {@code snapshotId}, or null
 * @param digestKind {@code content} or {@code manifest}, only with {@code digest}; or null
 * @param digest the subject's sha-256 digest value (64 lowercase hex), or null
 * @param issuer the credential {@code issuer}, or null
 * @param definition a definition id pinned by at least one record, or null
 * @param definitionDigest the sha-256 digest of that definition (64 lowercase hex), or null
 * @param parameters the JCS text of the parameters of that record, or null
 * @param profileId the id of a held profile whose requirement statements are searched, or null
 * @param profileDigest the digest of that profile, or null
 * @param statements the statements searched ({@code POST /v1/reports/search}); empty for none
 * @param includeWithdrawn whether withdrawn reports are listed too (PROJ-12); false hides them
 */
public record ReportFilter(
    @Nullable String assetId,
    @Nullable String representationId,
    @Nullable String snapshotId,
    @Nullable String digestKind,
    @Nullable String digest,
    @Nullable String issuer,
    @Nullable String definition,
    @Nullable String definitionDigest,
    @Nullable String parameters,
    @Nullable String profileId,
    @Nullable Sha256 profileDigest,
    List<IndexedStatement> statements,
    boolean includeWithdrawn) {

  /** The most statements of one search. */
  public static final int MAX_STATEMENTS = 1000;

  /** Checks the combinations. */
  public ReportFilter {
    statements = List.copyOf(statements);
    if (digestKind != null && !digestKind.equals("content") && !digestKind.equals("manifest")) {
      throw new IllegalArgumentException("digestKind must be content or manifest.");
    }
    if (digestKind != null && digest == null) {
      throw new IllegalArgumentException("digestKind needs digest.");
    }
    if (digest != null && !Sha256.isValid(digest)) {
      throw new IllegalArgumentException("digest must be 64 lowercase hex characters.");
    }
    if ((definitionDigest != null || parameters != null) && definition == null) {
      throw new IllegalArgumentException("definitionDigest and parameters need definition.");
    }
    if (definitionDigest != null && !Sha256.isValid(definitionDigest)) {
      throw new IllegalArgumentException("definitionDigest must be 64 lowercase hex characters.");
    }
    if ((profileId == null) != (profileDigest == null)) {
      throw new IllegalArgumentException("profile and profileDigest go together.");
    }
    if (profileId != null && !statements.isEmpty()) {
      throw new IllegalArgumentException("Search by a profile or by statements, not both.");
    }
    if (statements.size() > MAX_STATEMENTS) {
      throw new IllegalArgumentException("At most " + MAX_STATEMENTS + " statements.");
    }
  }

  /**
   * A builder without filters.
   *
   * @return the builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Whether a filter on the report entry is given: a binding field or the issuer.
   *
   * @return true if one is given
   */
  boolean hasEntryFilter() {
    return assetId != null
        || representationId != null
        || snapshotId != null
        || digest != null
        || issuer != null;
  }

  /**
   * A fingerprint of every filter, for the cursor: 16 hex characters.
   *
   * @return the fingerprint
   */
  String fingerprint() {
    List<String> parts = new ArrayList<>();
    parts.add("reports");
    add(parts, "assetId", assetId);
    add(parts, "representationId", representationId);
    add(parts, "snapshotId", snapshotId);
    add(parts, "digestKind", digestKind);
    add(parts, "digest", digest);
    add(parts, "issuer", issuer);
    add(parts, "definition", definition);
    add(parts, "definitionDigest", definitionDigest);
    add(parts, "parameters", parameters);
    add(parts, "profile", profileId);
    add(parts, "profileDigest", profileDigest == null ? null : profileDigest.hex());
    for (IndexedStatement s : statements) {
      parts.add("statement");
      parts.add(s.statementKey());
    }
    // Only when included: cursors made before PROJ-12 stay valid for the default
    add(parts, "withdrawn", includeWithdrawn ? "include" : null);
    return fingerprint(parts);
  }

  static String fingerprint(List<String> parts) {
    String key = IndexedStatement.key(parts.toArray(String[]::new));
    return HexFormat.of().formatHex(HexFormat.of().parseHex(key), 0, 8);
  }

  private static void add(List<String> parts, String name, @Nullable String value) {
    if (value != null) {
      parts.add(name);
      parts.add(value);
    }
  }

  /** Builds a filter. */
  public static final class Builder {
    private @Nullable String assetId;
    private @Nullable String representationId;
    private @Nullable String snapshotId;
    private @Nullable String digestKind;
    private @Nullable String digest;
    private @Nullable String issuer;
    private @Nullable String definition;
    private @Nullable String definitionDigest;
    private @Nullable String parameters;
    private @Nullable String profileId;
    private @Nullable Sha256 profileDigest;
    private List<IndexedStatement> statements = List.of();

    private boolean includeWithdrawn;

    private Builder() {}

    /**
     * Lists withdrawn reports too ({@code withdrawn=include}).
     *
     * @param value true to include them
     * @return this builder
     */
    public Builder includeWithdrawn(boolean value) {
      includeWithdrawn = value;
      return this;
    }

    /**
     * Sets the {@code assetId} filter.
     *
     * @param value the value, or null for none
     * @return this builder
     */
    public Builder assetId(@Nullable String value) {
      this.assetId = value;
      return this;
    }

    /**
     * Sets the {@code representationId} filter.
     *
     * @param value the value, or null for none
     * @return this builder
     */
    public Builder representationId(@Nullable String value) {
      this.representationId = value;
      return this;
    }

    /**
     * Sets the {@code snapshotId} filter.
     *
     * @param value the value, or null for none
     * @return this builder
     */
    public Builder snapshotId(@Nullable String value) {
      this.snapshotId = value;
      return this;
    }

    /**
     * Sets the subject digest filter.
     *
     * @param kind {@code content}, {@code manifest} or null
     * @param value the sha-256 value, or null for none
     * @return this builder
     */
    public Builder subjectDigest(@Nullable String kind, @Nullable String value) {
      this.digestKind = kind;
      this.digest = value;
      return this;
    }

    /**
     * Sets the issuer filter.
     *
     * @param value the issuer, or null for none
     * @return this builder
     */
    public Builder issuer(@Nullable String value) {
      this.issuer = value;
      return this;
    }

    /**
     * Sets the definition filter.
     *
     * @param id the definition id, or null for none
     * @param digest the definition's sha-256 value, or null
     * @param parametersJcs the JCS text of the parameters, or null
     * @return this builder
     */
    public Builder definition(
        @Nullable String id, @Nullable String digest, @Nullable String parametersJcs) {
      this.definition = id;
      this.definitionDigest = digest;
      this.parameters = parametersJcs;
      return this;
    }

    /**
     * Sets the profile whose requirement statements are searched.
     *
     * @param id the profile id, or null for none
     * @param digest the profile digest, or null for none
     * @return this builder
     */
    public Builder profile(@Nullable String id, @Nullable Sha256 digest) {
      this.profileId = id;
      this.profileDigest = digest;
      return this;
    }

    /**
     * Sets the statements searched.
     *
     * @param value the statements, at most {@link #MAX_STATEMENTS}
     * @return this builder
     */
    public Builder statements(List<IndexedStatement> value) {
      this.statements = Objects.requireNonNull(value, "statements");
      return this;
    }

    /**
     * Builds the filter.
     *
     * @return the filter
     * @throws IllegalArgumentException if a combination is refused
     */
    public ReportFilter build() {
      return new ReportFilter(
          assetId,
          representationId,
          snapshotId,
          digestKind,
          digest,
          issuer,
          definition,
          definitionDigest,
          parameters,
          profileId,
          profileDigest,
          statements,
          includeWithdrawn);
    }
  }
}
