package dev.codespire.contract.port;

import dev.codespire.contract.scm.RepoRef;

/** Factory-only. Inspect the numbered request in its original repository, never search by branch.
 * Implementations refuse forks, ambiguous merge evidence and changes before sending. No ref writes. */
public interface PullRequestCloser {
    record Target(RepoRef repository, long number, String url, String author, String branch, String base, String head) {
        public Target {
            if (repository == null || number <= 0 || url == null || url.isBlank() || author == null || author.isBlank()
                    || branch == null || branch.isBlank() || branch.equals(base) || base == null || base.isBlank()
                    || head == null || !head.matches("[0-9a-f]{40}"))
                throw new IllegalArgumentException("Incomplete pull request identity");
        }
    }

    enum State { OPEN, CLOSED, MERGED }

    State inspect(Target target);

    /** An answer, including success, must be reconciled by inspecting the same target. */
    void close(Target target);
}
