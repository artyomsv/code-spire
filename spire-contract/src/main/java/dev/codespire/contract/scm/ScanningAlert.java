package dev.codespire.contract.scm;

/**
 * One open code scanning alert, as the review reads it (review quality increment 6a). Read on demand at diff-fetch.
 * The message and the path come from the analysis of the pull request's own code, so they are untrusted data.
 *
 * @param tool     the scanner, for example {@code CodeQL} or {@code Semgrep OSS}
 * @param rule     the scanner's rule id
 * @param severity the security severity when the scanner gives one, else the rule's severity; may be null
 * @param path     the repository path of the alert's most recent instance
 * @param line     its first line, or 0 when unknown
 * @param message  the instance's message
 */
public record ScanningAlert(String tool, String rule, String severity, String path, int line, String message) {
}
