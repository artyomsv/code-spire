package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import org.jboss.logging.Logger;

/**
 * The newest claim round that posted on a commit. A post of an older round can arrive after it, sent again from the
 * dead-letter queue for example, and would change the review, the label and the summary back (artyomsv/code-spire#783).
 * Its own claims do not show it that, so the newest round is kept in a place that all rounds of the commit read.
 */
final class PostingRound {

    /** The commit part of the marks: no claim space has this name, and a Re-run clears none that has the separator. */
    private static final String SPACE_SUFFIX = PostComments.CLAIM_ROUND_SEPARATOR + "posting";
    private static final String MARK_PREFIX = "POSTED_ROUND#";
    private static final String STARTED = "started";
    private static final Logger LOG = Logger.getLogger(PostingRound.class);

    private PostingRound() {
    }

    /** Whether {@code command} may write on the forge; its round is then the newest. The same round may come again. */
    static boolean admits(CommentIdempotencyStore store, PostComments command) {
        String space = command.commit() + SPACE_SUFFIX;
        int newest = store.postedFor(command.reviewId(), space).keySet().stream()
                .mapToInt(mark -> Integer.parseInt(mark.substring(MARK_PREFIX.length()))).max().orElse(0);
        if (newest > command.claimRound()) {
            LOG.warnf("Abandoning PostComments for %s: it is of claim round %d, and round %d posted on %s",
                    command.reviewId(), command.claimRound(), newest, command.commit());
            return false;
        }
        if (newest < command.claimRound()) {
            String mark = MARK_PREFIX + command.claimRound();
            store.claim(command.reviewId(), space, mark);
            store.markPosted(command.reviewId(), space, mark, STARTED);
        }
        return true;
    }
}
