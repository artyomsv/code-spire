package dev.codespire.contract.port;

import dev.codespire.contract.scm.OpenReviewThread;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The review threads of one pull request, for a land that answers and resolves the threads its approval listed
 * (artyomsv/code-spire#655). Bound to the pull request and to the account that acts, so a thread read here is the one
 * written to. A read that fails or that cannot be finished throws: a part of the list is never answered as the whole.
 */
public interface ReviewThreads {

    /**
     * One read of every thread.
     *
     * @param open       the unresolved threads
     * @param resolvedBy who resolved each other thread: the {@link OpenReviewThread#ref} to the stable provider id,
     *                   without the threads whose resolver the forge does not name
     */
    record Snapshot(List<OpenReviewThread> open, Map<String, String> resolvedBy) {
        public Snapshot {
            open = List.copyOf(open);
            resolvedBy = Map.copyOf(resolvedBy);
        }
    }

    Snapshot read();

    /** The thread as it is now; empty once it is resolved or gone. */
    Optional<OpenReviewThread> again(OpenReviewThread thread);

    void reply(OpenReviewThread thread, String bodyMd);

    /** Resolves the thread. Returns only when the forge said that it is resolved; any other answer throws. */
    void resolve(OpenReviewThread thread);
}
