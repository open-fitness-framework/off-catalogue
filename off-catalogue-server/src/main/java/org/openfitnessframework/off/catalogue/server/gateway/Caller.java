package org.openfitnessframework.off.catalogue.server.gateway;

import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.ownership.Publisher;

/**
 * A caller with a valid gateway token.
 *
 * @param sub the token's {@code sub}
 * @param publisher whether the role claim names the publisher role
 * @param label the public label from the label claim, or null
 */
public record Caller(String sub, boolean publisher, @Nullable String label) {

  /**
   * The publisher handed to the store; the later write endpoints call this only after checking
   * {@link #publisher()} (otherwise {@code 403}).
   *
   * @return sub and label
   */
  public Publisher asPublisher() {
    return new Publisher(sub, label);
  }

  /** The label only; the sub is personal data. */
  @Override
  public String toString() {
    return "Caller[publisher=" + publisher + ", label=" + label + "]";
  }
}
