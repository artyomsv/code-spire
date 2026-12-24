package dev.codespire.contract.port;

import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.scm.ThreadResolvedBy;
import dev.codespire.contract.scm.ThreadTranscript;

import java.util.Map;

/**
 * Read a review thread back from the SCM on demand (spec §5, §7) — the conversation is never stored
 * (ADR-011). {@code ThreadRef} is opaque: a comment id on GitHub/Bitbucket, a discussion_id on GitLab.
 */
public interface ThreadSource {

    ScmType type();

    ThreadTranscript fetchThread(RepoRef repo, long prId, ThreadRef thread);

    /**
     * The pull request's resolved review threads and who resolved each, keyed by {@link ThreadRef#value()}
     * (round-aware re-review, slice 3: a thread a person resolved declines its finding). A thread whose resolver is
     * unknown is left out. Empty where the forge cannot say who resolved a thread: GitHub only today.
     */
    default Map<String, ThreadResolvedBy> resolvedThreads(RepoRef repo, long prId) {
        return Map.of();
    }
}
