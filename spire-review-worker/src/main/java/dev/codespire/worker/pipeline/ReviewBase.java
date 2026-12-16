package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.RepoRef;
import org.jboss.logging.Logger;

import java.util.Optional;

/**
 * The target branch head a posted review saw, so the next round reads only the change since that review when the pull
 * request's base did not move back (review of PR #535). The pull request diff is taken against the target branch: when
 * that branch is moved back to an earlier commit, files and lines the last review never saw join the pull request
 * diff while the head's own history does not change, so the change since the last head misses them. A target branch
 * that only moved forward adds nothing to the pull request diff that its own change since the last head does not
 * show. Only a commit id is stored, under the posted head's claims (ADR-011).
 */
final class ReviewBase {

    static final String KEY = "base#target";

    private static final Logger LOG = Logger.getLogger(ReviewBase.class);

    /** The review and the pull request's target branch whose head is kept. */
    record Target(String reviewId, RepoRef repo, String targetBranch) {

        /** The review's target: its pull request's repository and target branch. */
        static Target of(String reviewId, dev.codespire.contract.scm.PullRequest pr) {
            return new Target(reviewId, pr.repo(), pr.targetBranch());
        }
    }

    private final CommentIdempotencyStore idempotency;
    private final DiffSource source;
    private final String reviewId;
    private final RepoRef repo;
    private final String targetBranch;

    ReviewBase(CommentIdempotencyStore idempotency, DiffSource source, Target target) {
        this.idempotency = idempotency;
        this.source = source;
        this.reviewId = target.reviewId();
        this.repo = target.repo();
        this.targetBranch = target.targetBranch();
    }

    /** Stores the target branch head once for a posted {@code commit}. Never throws: a fault stores nothing. */
    void remember(String commit) {
        try {
            Optional<String> head = targetHead();
            if (head.isEmpty()) {
                return;
            }
            switch (idempotency.claim(reviewId, commit, KEY)) {
                case CommentIdempotencyStore.Claim.AlreadyPosted ignored -> { }
                case CommentIdempotencyStore.Claim.Post ignored -> idempotency.markPosted(reviewId, commit, KEY, head.get());
            }
        } catch (RuntimeException e) {
            LOG.infof("No target head kept for %s at %s: %s", reviewId, commit, e.getClass().getSimpleName());
        }
    }

    /**
     * True when the target branch head stored for {@code priorHead} is today's or an ancestor of it. Nothing stored (a
     * review posted before this existed, or a Re-run that cleared it), a forge that cannot say (Bitbucket), or a fault
     * is false: the next round reads the whole change.
     */
    boolean unmovedSince(String priorHead) {
        try {
            String then = idempotency.postedFor(reviewId, priorHead).get(KEY);
            Optional<String> now = targetHead();
            if (then == null || now.isEmpty()) {
                return false;
            }
            return Commits.matches(then, now.get()) || source.isAncestor(repo, then, now.get()).orElse(false);
        } catch (RuntimeException e) {
            LOG.infof("Target head of %s unknown: %s", reviewId, e.getClass().getSimpleName());
            return false;
        }
    }

    /** {@code diff} with nothing to send when the base moved back since its prior head; the scope bound is kept. */
    InterHeadDiff limit(InterHeadDiff diff) {
        if (diff instanceof InterHeadDiff.Changed changed && !changed.patches().isEmpty()
                && !unmovedSince(changed.priorHead())) {
            return changed.withoutPatches();
        }
        return diff;
    }

    /**
     * The round's delta: {@code diff}, recovered through a force push from the pull request's diff then and
     * {@code pullRequest} (used only when it is of {@code head}), then {@link #limit limited}.
     */
    InterHeadDiff deltaOf(InterHeadDiff diff, Diff pullRequest, String head) {
        return limit(new ForcePushDelta(idempotency, source, new Target(reviewId, repo, targetBranch))
                .recover(diff, pullRequest, head));
    }

    private Optional<String> targetHead() {
        if (targetBranch == null || targetBranch.isBlank()) {
            return Optional.empty();
        }
        String head = source.fetchBranchHead(repo, targetBranch);
        return RoundPrompts.isCommitId(head) ? Optional.of(head) : Optional.empty();
    }
}
