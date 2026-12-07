package org.openfitnessframework.off.catalogue.e2e.perf;

/** A run that stops: the step that failed and why (EC-3, EC-4, EC-9). */
final class PerfFailure extends Exception {

  private static final long serialVersionUID = 1L;

  private final String step;

  PerfFailure(String step, String message) {
    super(message);
    this.step = step;
  }

  PerfFailure(String step, String message, Throwable cause) {
    super(message, cause);
    this.step = step;
  }

  String step() {
    return step;
  }
}
