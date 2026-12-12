package dev.codespire.contract.review;

/**
 * A new finding the worker did not post because it matched a declined one (round-aware re-review, slice 3). The
 * posted body names it, so a wrong match is visible. {@code message} may quote source, like a finding.
 */
public record DroppedMatch(String path, int line, Severity severity, String message) {
}
