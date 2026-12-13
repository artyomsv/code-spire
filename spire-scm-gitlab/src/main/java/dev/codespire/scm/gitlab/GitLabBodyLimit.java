package dev.codespire.scm.gitlab;

import dev.codespire.contract.port.ForgeBodyLimit;
import dev.codespire.contract.scm.RepoRef;

/** The most GitLab takes in one note, and the clip to it (artyomsv/code-spire#529). */
final class GitLabBodyLimit {

    /** In UTF-8 bytes: GitLab's API documents 1,000,000 characters. */
    static final int BODY_LIMIT = 999_000;

    private GitLabBodyLimit() {
    }

    /** A body as GitLab accepts it: clipped to its limit, logged when cut. */
    static String fit(RepoRef repo, long prId, String bodyMd) {
        return ForgeBodyLimit.fit(bodyMd, BODY_LIMIT, repo.full() + "#" + prId);
    }
}
