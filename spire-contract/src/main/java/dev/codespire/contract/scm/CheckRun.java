package dev.codespire.contract.scm;

/**
 * One CI check on a commit, as the review reads it (review quality increment 6a): its name, its conclusion, and how
 * to read its log. Read on demand at diff-fetch and never stored apart from the review's context.
 *
 * @param name       the check's name, as the forge shows it; written by the repository's CI configuration
 * @param conclusion lower case: {@code success}, {@code failure}, {@code timed_out}, {@code cancelled},
 *                   {@code skipped}, {@code neutral}, {@code action_required}, {@code startup_failure}, {@code stale},
 *                   or the status while it runs ({@code queued}, {@code in_progress}, {@code pending}), or
 *                   {@code error} for a commit status
 * @param logRef     the forge's handle for {@code DiffSource.fetchCheckLogTail}, or null when it has no log the
 *                   reviewer can read (a commit status, a check from another app)
 */
public record CheckRun(String name, String conclusion, String logRef) {

    /** True for a conclusion that means the check failed on this commit. */
    public boolean failed() {
        return switch (conclusion == null ? "" : conclusion) {
            case "failure", "timed_out", "startup_failure", "error" -> true;
            default -> false;
        };
    }
}
