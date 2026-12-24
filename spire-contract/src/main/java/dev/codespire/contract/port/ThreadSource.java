package dev.codespire.contract.port;

import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.scm.ThreadResolvedBy;
import dev.codespire.contract.scm.ThreadTranscript;

import java.util.List;
import java.util.Map;
import java.util.Optional;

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

    /**
     * Every unresolved review thread of the pull request, with who opened it and who spoke last (land,
     * artyomsv/code-spire#655). Empty where the forge cannot say. A read that fails or that cannot be finished throws:
     * a part of the list is never answered as the whole.
     */
    default Optional<List<OpenReviewThread>> openThreads(RepoRef repo, long prId) {
        return Optional.empty();
    }
}
