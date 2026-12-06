package org.openfitnessframework.off.catalogue.health;

/** The check of one component. */
public interface HealthCheck {

  /**
   * The component's name in {@code /health}, e.g. {@code db}.
   *
   * @return the name
   */
  String name();

  /**
   * Whether the catalogue cannot serve without the component: a critical component that is down
   * makes {@code /readyz} fail and {@code /health} report {@code down}.
   *
   * @return true if critical
   */
  boolean critical();

  /**
   * Checks the component once; returns normally if it is up.
   *
   * @throws ComponentDownException if it is down, with a safe description of the cause
   */
  void check() throws ComponentDownException;
}
