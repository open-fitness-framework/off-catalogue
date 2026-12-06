package org.openfitnessframework.off.catalogue.health;

import java.util.List;

/**
 * The results of a health run.
 *
 * @param components one result per checked component, in the order of the checks
 */
public record HealthReport(List<ComponentResult> components) {

  /** The overall status. */
  public enum Status {
    /** Every component is up. */
    UP,
    /** Only non-critical components are down. */
    DEGRADED,
    /** A critical component is down. */
    DOWN
  }

  /** Copies the list. */
  public HealthReport {
    components = List.copyOf(components);
  }

  /**
   * The overall status: {@code DOWN} if a critical component is down, {@code DEGRADED} if only
   * non-critical ones are, otherwise {@code UP}.
   *
   * @return the status
   */
  public Status status() {
    Status status = Status.UP;
    for (ComponentResult component : components) {
      if (!component.up()) {
        if (component.critical()) {
          return Status.DOWN;
        }
        status = Status.DEGRADED;
      }
    }
    return status;
  }
}
