package org.openfitnessframework.off.catalogue.server.pages;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The optional operator details of the combined deployment (PROJ-15 AC-20), shown in the page
 * footer and, for name, URL and e-mail, in the DCAT catalog. Every value is optional; an unset one
 * shows nothing.
 *
 * @param name {@code OFC_OPERATOR_NAME}, at most 200 characters
 * @param url {@code OFC_OPERATOR_URL}, an absolute http(s) URL
 * @param email {@code OFC_CONTACT_EMAIL}, an e-mail address
 * @param legalNoticeUrl {@code OFC_LEGAL_NOTICE_URL}, an absolute http(s) URL
 * @param privacyUrl {@code OFC_PRIVACY_URL}, an absolute http(s) URL
 */
public record OperatorSettings(
    @Nullable String name,
    @Nullable String url,
    @Nullable String email,
    @Nullable String legalNoticeUrl,
    @Nullable String privacyUrl) {

  /** The longest operator name, in characters. */
  public static final int MAX_NAME_LENGTH = 200;

  /** The longest URL or e-mail address, in characters. */
  public static final int MAX_LENGTH = 2048;

  /**
   * A plain e-mail address: a local part of letters, digits and {@code . _ % + -}, {@code @}, a
   * domain with at least one dot. The characters are those that need no escaping in a {@code
   * mailto:} IRI.
   */
  private static final Pattern EMAIL =
      Pattern.compile(
          "[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
              + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+");

  /** Checks the values. */
  public OperatorSettings {
    check("OFC_OPERATOR_NAME", name, OperatorSettings::isValidName);
    check("OFC_OPERATOR_URL", url, OperatorSettings::isValidUrl);
    check("OFC_CONTACT_EMAIL", email, OperatorSettings::isValidEmail);
    check("OFC_LEGAL_NOTICE_URL", legalNoticeUrl, OperatorSettings::isValidUrl);
    check("OFC_PRIVACY_URL", privacyUrl, OperatorSettings::isValidUrl);
  }

  /**
   * No operator details.
   *
   * @return the empty settings
   */
  public static OperatorSettings none() {
    return new OperatorSettings(null, null, null, null, null);
  }

  /**
   * The settings from raw values: blank values count as unset, the others are trimmed.
   *
   * @param name {@code OFC_OPERATOR_NAME}
   * @param url {@code OFC_OPERATOR_URL}
   * @param email {@code OFC_CONTACT_EMAIL}
   * @param legalNoticeUrl {@code OFC_LEGAL_NOTICE_URL}
   * @param privacyUrl {@code OFC_PRIVACY_URL}
   * @return the settings
   * @throws IllegalArgumentException naming the first invalid setting
   */
  public static OperatorSettings of(
      @Nullable String name,
      @Nullable String url,
      @Nullable String email,
      @Nullable String legalNoticeUrl,
      @Nullable String privacyUrl) {
    return new OperatorSettings(
        blankToNull(name),
        blankToNull(url),
        blankToNull(email),
        blankToNull(legalNoticeUrl),
        blankToNull(privacyUrl));
  }

  /**
   * Whether any detail is set.
   *
   * @return true if at least one value is set
   */
  public boolean any() {
    return name != null
        || url != null
        || email != null
        || legalNoticeUrl != null
        || privacyUrl != null;
  }

  /**
   * The {@code mailto:} link of the e-mail address.
   *
   * @return the link, or null without an address
   */
  public @Nullable String mailto() {
    return email == null ? null : "mailto:" + email;
  }

  private interface Rule {
    boolean test(String value);
  }

  private static void check(String setting, @Nullable String value, Rule rule) {
    if (value != null && !rule.test(value)) {
      throw new IllegalArgumentException("Invalid " + setting + ": " + describe(setting) + ".");
    }
  }

  private static String describe(String setting) {
    return switch (setting) {
      case "OFC_OPERATOR_NAME" ->
          "use 1 to " + MAX_NAME_LENGTH + " characters without control characters";
      case "OFC_CONTACT_EMAIL" -> "use an e-mail address such as contact@example.org";
      default -> "use an absolute http or https URL";
    };
  }

  private static @Nullable String blankToNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  /**
   * Whether a value can be the operator name: 1 to 200 characters, no control characters.
   *
   * @param name the candidate
   * @return true if valid
   */
  static boolean isValidName(String name) {
    int length = name.codePointCount(0, name.length());
    return length >= 1
        && length <= MAX_NAME_LENGTH
        && name.codePoints().noneMatch(Character::isISOControl);
  }

  /**
   * Whether a value is an absolute http(s) URL with a host and no user info.
   *
   * @param url the candidate
   * @return true if valid
   */
  static boolean isValidUrl(String url) {
    if (url.length() > MAX_LENGTH || url.codePoints().anyMatch(c -> c <= 0x20 || c == 0x7f)) {
      return false;
    }
    try {
      URI uri = new URI(url);
      String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
      return (scheme.equals("http") || scheme.equals("https"))
          && uri.getHost() != null
          && uri.getRawUserInfo() == null;
    } catch (URISyntaxException e) {
      return false;
    }
  }

  /**
   * Whether a value is a plain e-mail address.
   *
   * @param email the candidate
   * @return true if valid
   */
  static boolean isValidEmail(String email) {
    return email.length() <= 254 && EMAIL.matcher(email).matches();
  }
}
