package org.openfitnessframework.off.catalogue.server.pages;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the templates show, already formatted: one record per page and the rows of its tables. Text
 * from stored documents is passed as it is; the templates escape it.
 */
public final class Views {

  private Views() {}

  /**
   * A list page's "Next page" link.
   *
   * @param url the URL of the next page, or null on the last page
   */
  public record Pager(@Nullable String url) {}

  /**
   * The metadata of a held digest that every detail page shows.
   *
   * @param hex the digest
   * @param artifactType the artifact type
   * @param mediaType the media type
   * @param size the size, formatted
   * @param storedAt the storage time
   * @param publisherLabel the publisher label, or null (nothing is shown then)
   * @param withdrawnAt the withdrawal time, or null
   * @param download the byte URL
   */
  public record Held(
      String hex,
      String artifactType,
      String mediaType,
      String size,
      String storedAt,
      @Nullable String publisherLabel,
      @Nullable String withdrawnAt,
      String download) {}

  /**
   * A version of an id in the versions list.
   *
   * @param version the document version, or null
   * @param hex the digest
   * @param href the page of the version
   * @param storedAt the storage time
   * @param withdrawnAt the withdrawal time, or null
   * @param current whether it is the version on this page
   */
  public record VersionRow(
      @Nullable String version,
      String hex,
      String href,
      String storedAt,
      @Nullable String withdrawnAt,
      boolean current) {}

  /**
   * The versions of an id.
   *
   * @param rows the first versions, oldest first
   * @param moreUrl the URL of the full list (API) when there are more, or null
   */
  public record Versions(List<VersionRow> rows, @Nullable String moreUrl) {
    /** Copies the list. */
    public Versions {
      rows = List.copyOf(rows);
    }
  }

  /** The home page. */
  public record HomeView(Layout layout) {}

  /**
   * A profile in a list.
   *
   * @param name the name
   * @param id the id
   * @param version the version
   * @param purposeId the purpose id
   * @param href its page
   * @param withdrawnAt the withdrawal time, or null
   */
  public record ProfileRow(
      String name,
      String id,
      String version,
      String purposeId,
      String href,
      @Nullable String withdrawnAt) {}

  /**
   * {@code /profiles}.
   *
   * @param layout the layout
   * @param purpose the {@code purpose} filter as given, or null
   * @param definition the {@code definition} filter as given, or null
   * @param definitionDigest the {@code definitionDigest} filter as given, or null
   * @param withdrawn whether withdrawn profiles are included
   * @param rows the profiles of this page
   * @param pager the next page
   */
  public record ProfilesView(
      Layout layout,
      @Nullable String purpose,
      @Nullable String definition,
      @Nullable String definitionDigest,
      boolean withdrawn,
      List<ProfileRow> rows,
      Pager pager) {
    /** Copies the list. */
    public ProfilesView {
      rows = List.copyOf(rows);
    }
  }

  /**
   * A requirement of a profile.
   *
   * @param id the requirement id
   * @param description the description, or null
   * @param definitionId the pinned definition id
   * @param definitionDigest the pinned digest value
   * @param definitionHref the page of the definition
   * @param parameters the parameters as indented JSON
   * @param condition the condition as text, or null
   */
  public record RequirementRow(
      String id,
      @Nullable String description,
      String definitionId,
      String definitionDigest,
      String definitionHref,
      String parameters,
      @Nullable String condition) {}

  /**
   * {@code /profiles/<hex>}.
   *
   * @param layout the layout
   * @param held the metadata
   * @param id the profile id
   * @param version the version
   * @param name the name
   * @param purposeId the purpose id
   * @param purposeDescription the purpose description, or null
   * @param requirements the requirements in document order
   * @param versions the versions of the id
   * @param reportsAction the action of the "Reports for a snapshot" form
   */
  public record ProfileView(
      Layout layout,
      Held held,
      String id,
      String version,
      String name,
      String purposeId,
      @Nullable String purposeDescription,
      List<RequirementRow> requirements,
      Versions versions,
      String reportsAction) {
    /** Copies the list. */
    public ProfileView {
      requirements = List.copyOf(requirements);
    }
  }

  /**
   * A definition in a list.
   *
   * @param name the name
   * @param id the id
   * @param version the version
   * @param kind the kind
   * @param href its page
   * @param withdrawnAt the withdrawal time, or null
   */
  public record DefinitionRow(
      String name,
      String id,
      String version,
      String kind,
      String href,
      @Nullable String withdrawnAt) {}

  /**
   * {@code /definitions}.
   *
   * @param layout the layout
   * @param kind the {@code kind} filter as given, or null
   * @param prefix the {@code prefix} filter as given, or null
   * @param withdrawn whether withdrawn definitions are included
   * @param rows the definitions of this page
   * @param pager the next page
   */
  public record DefinitionsView(
      Layout layout,
      @Nullable String kind,
      @Nullable String prefix,
      boolean withdrawn,
      List<DefinitionRow> rows,
      Pager pager) {
    /** Copies the list. */
    public DefinitionsView {
      rows = List.copyOf(rows);
    }
  }

  /**
   * A member of a definition shown as the document states it.
   *
   * @param label the label
   * @param value the value
   * @param mono whether it is shown in the monospace style (URIs)
   */
  public record Member(String label, String value, boolean mono) {}

  /**
   * {@code /definitions/<hex>}.
   *
   * @param layout the layout
   * @param held the metadata
   * @param id the definition id
   * @param version the version
   * @param name the name
   * @param kind the kind
   * @param members description, assessed property, interpretation, value type and unit as stated
   * @param parameterSchema the parameter schema as indented JSON, or null
   * @param versions the versions of the id
   * @param profiles the profiles that pin this digest (first page)
   * @param moreProfilesUrl the list of all of them when there are more, or null
   * @param reportsUrl the reports with records for this definition
   */
  public record DefinitionView(
      Layout layout,
      Held held,
      String id,
      String version,
      String name,
      String kind,
      List<Member> members,
      @Nullable String parameterSchema,
      Versions versions,
      List<ProfileRow> profiles,
      @Nullable String moreProfilesUrl,
      String reportsUrl) {
    /** Copies the lists. */
    public DefinitionView {
      members = List.copyOf(members);
      profiles = List.copyOf(profiles);
    }
  }

  /**
   * An issuer in a list.
   *
   * @param issuer the issuer URI
   * @param href its page
   * @param lastReportAt when its newest report digest was stored
   * @param reportCount the number of report ids
   */
  public record IssuerRow(String issuer, String href, String lastReportAt, long reportCount) {}

  /**
   * {@code /issuers}.
   *
   * @param layout the layout
   * @param prefix the {@code prefix} filter as given, or null
   * @param rows the issuers of this page
   * @param pager the next page
   */
  public record IssuersView(
      Layout layout, @Nullable String prefix, List<IssuerRow> rows, Pager pager) {
    /** Copies the list. */
    public IssuersView {
      rows = List.copyOf(rows);
    }
  }

  /**
   * A key an issuer used.
   *
   * @param kid the {@code kid}
   * @param firstReportAt first use
   * @param lastReportAt last use
   */
  public record KidRow(String kid, String firstReportAt, String lastReportAt) {}

  /**
   * {@code /issuers/entry?issuer=<uri>}.
   *
   * @param layout the layout
   * @param issuer the issuer URI
   * @param jwksUrl where it publishes its keys
   * @param firstReportAt when its first report digest was stored
   * @param lastReportAt when its newest report digest was stored
   * @param reportCount the number of report ids
   * @param kids the keys used, newest use first
   * @param kidsTruncated whether it used more keys than listed
   * @param reportsUrl its reports
   */
  public record IssuerView(
      Layout layout,
      String issuer,
      String jwksUrl,
      String firstReportAt,
      String lastReportAt,
      long reportCount,
      List<KidRow> kids,
      boolean kidsTruncated,
      String reportsUrl) {
    /** Copies the list. */
    public IssuerView {
      kids = List.copyOf(kids);
    }
  }

  /**
   * A report in a search result.
   *
   * @param href its page
   * @param id the report id
   * @param snapshotId the snapshot id of the binding
   * @param issuer the issuer URI
   * @param issuerHref the issuer's page
   * @param issuedAt the report's {@code issuedAt}
   * @param validFrom the credential's {@code validFrom}
   * @param validUntil the credential's {@code validUntil}, or null
   * @param equivocation whether it is an equivocating variant
   * @param matches the matched requirement ids (with a profile), else empty
   * @param withdrawnAt the withdrawal time, or null
   */
  public record ReportRow(
      String href,
      String id,
      String snapshotId,
      String issuer,
      String issuerHref,
      String issuedAt,
      String validFrom,
      @Nullable String validUntil,
      boolean equivocation,
      List<String> matches,
      @Nullable String withdrawnAt) {
    /** Copies the list. */
    public ReportRow {
      matches = List.copyOf(matches);
    }
  }

  /**
   * The filters of {@code /reports} as given (null when not given).
   *
   * @param snapshotId snapshot id
   * @param assetId asset id
   * @param representationId representation id
   * @param digest subject digest
   * @param digestKind {@code content} or {@code manifest}
   * @param issuer issuer URI
   * @param definition definition id
   * @param definitionDigest definition digest
   * @param parameters parameters JSON
   * @param profile profile id
   * @param profileDigest profile digest
   * @param withdrawn whether withdrawn reports are included
   */
  public record ReportFilters(
      @Nullable String snapshotId,
      @Nullable String assetId,
      @Nullable String representationId,
      @Nullable String digest,
      @Nullable String digestKind,
      @Nullable String issuer,
      @Nullable String definition,
      @Nullable String definitionDigest,
      @Nullable String parameters,
      @Nullable String profile,
      @Nullable String profileDigest,
      boolean withdrawn) {}

  /**
   * {@code /reports}.
   *
   * @param layout the layout
   * @param filters the filters as given
   * @param withProfile whether a profile was searched
   * @param rows the reports of this page
   * @param pager the next page
   */
  public record ReportsView(
      Layout layout,
      ReportFilters filters,
      boolean withProfile,
      List<ReportRow> rows,
      Pager pager) {
    /** Copies the list. */
    public ReportsView {
      rows = List.copyOf(rows);
    }
  }

  /**
   * A statement (assertion record) of a report.
   *
   * @param id the record id, or null
   * @param kind the record kind, or null
   * @param definitionId the definition id
   * @param definitionDigest the definition digest value
   * @param definitionHref the definition's page
   * @param parameters the parameters as indented JSON
   * @param result what the record found, as plain text: the value with its type and unit, the
   *     outcome of a test, the execution status (empty when the record states none)
   * @param details the record's details as indented JSON, or null when it has none
   */
  public record StatementRow(
      @Nullable String id,
      @Nullable String kind,
      String definitionId,
      String definitionDigest,
      String definitionHref,
      String parameters,
      List<Member> result,
      @Nullable String details) {
    public StatementRow {
      result = List.copyOf(result);
    }
  }

  /**
   * An evidence or method ref of a report.
   *
   * @param role what it is (e.g. {@code method}, {@code evidence log})
   * @param id the ref id
   * @param algorithm the digest algorithm
   * @param digest the digest value
   * @param href the generic digest page when the catalogue holds it, otherwise null
   */
  public record RefRow(
      String role, String id, String algorithm, String digest, @Nullable String href) {}

  /**
   * Another report with the same issuer and id and different content.
   *
   * @param hex its digest
   * @param href its page
   * @param storedAt when it was stored
   */
  public record VariantRow(String hex, String href, String storedAt) {}

  /**
   * The subject binding of a report.
   *
   * @param assetId the asset id
   * @param representationId the representation id
   * @param snapshotId the snapshot id
   * @param digestKind the digest kind
   * @param digestAlgorithm the digest algorithm
   * @param digest the digest value
   */
  public record Binding(
      @Nullable String assetId,
      @Nullable String representationId,
      @Nullable String snapshotId,
      @Nullable String digestKind,
      @Nullable String digestAlgorithm,
      @Nullable String digest) {}

  /**
   * {@code /reports/<hex>}.
   *
   * @param layout the layout
   * @param held the metadata
   * @param id the report id
   * @param issuer the issuer URI
   * @param issuerHref the issuer's page
   * @param kid the {@code kid}
   * @param binding the subject binding
   * @param times label and value of each time (issued, valid from/until, assessment end)
   * @param statements the statements
   * @param refs the method and evidence refs
   * @param payload the decoded payload as indented JSON
   * @param equivocation whether the issuer stored another report with this id and other content
   * @param variants the other variants
   * @param moreVariantsUrl the full versions list when it holds more, or null
   */
  public record ReportView(
      Layout layout,
      Held held,
      String id,
      String issuer,
      String issuerHref,
      String kid,
      Binding binding,
      List<Member> times,
      List<StatementRow> statements,
      List<RefRow> refs,
      String payload,
      boolean equivocation,
      List<VariantRow> variants,
      @Nullable String moreVariantsUrl) {
    /** Copies the lists. */
    public ReportView {
      times = List.copyOf(times);
      statements = List.copyOf(statements);
      refs = List.copyOf(refs);
      variants = List.copyOf(variants);
    }
  }

  /**
   * {@code /digests/<hex>}.
   *
   * @param layout the layout
   * @param held the metadata
   * @param ids the ids the digest is held under
   * @param idsTruncated whether it is held under more ids
   */
  public record DigestView(Layout layout, Held held, List<String> ids, boolean idsTruncated) {
    /** Copies the list. */
    public DigestView {
      ids = List.copyOf(ids);
    }
  }

  /**
   * An error page.
   *
   * @param layout the layout
   * @param status the HTTP status
   * @param code the problem code
   * @param detail the explanation
   * @param deletedAt for a deleted digest: when, else null
   * @param reason for a deleted digest: the reason category, else null
   */
  public record ErrorView(
      Layout layout,
      int status,
      String code,
      String detail,
      @Nullable String deletedAt,
      @Nullable String reason) {}
}
