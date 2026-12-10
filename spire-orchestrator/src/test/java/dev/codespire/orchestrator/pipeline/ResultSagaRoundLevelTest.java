package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.OptionalInt;

import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.generated;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * From the repository's "Only Major and above block from round" (V134) a repository blocking at Minor blocks at Major
 * (round-aware re-review, spec §3 and §7). The fixture is shared with {@link ResultSagaBlockApprovalAtTest}.
 */
class ResultSagaRoundLevelTest {

    private final ResultSagaVerdictFixture fx = new ResultSagaVerdictFixture();

    private ActionCommand.PostComments post() {
        fx.saga().on(generated());
        return assertInstanceOf(ActionCommand.PostComments.class, fx.emitted.getLast());
    }

    private void minorRepository(int postedBefore) {
        fx.level = Optional.of(BlockApprovalAt.MINOR);
        fx.minorOnly = true;
        fx.posted = OptionalInt.of(postedBefore);
    }

    @Test
    void aMinorHoldsThePullRequestInRoundTwo() {
        minorRepository(1);

        ActionCommand.PostComments post = post();

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post.verdict());
        assertFalse(post.findings().summary().contains("**Round"), post.findings().summary());
    }

    @Test
    void aMinorNoLongerHoldsItInRoundThree() {
        minorRepository(2);

        ActionCommand.PostComments post = post();

        assertEquals(ReviewVerdict.APPROVE, post.verdict());
        assertTrue(post.findings().summary().startsWith("**Round 3.** From round 3 only findings at Major and above "
                + "block this pull request; 1 open finding below Major does not.\n\n"), post.findings().summary());
        assertTrue(fx.timelineLines.contains("ReviewVerdictDecided verdict:APPROVE · assessment:APPROVE · "
                + "no_open_at_or_above_major · round 3, repository level minor"), fx.timelineLines.toString());
    }

    @Test
    void aMajorStillHoldsItInRoundThree() {
        fx.level = Optional.of(BlockApprovalAt.MINOR);
        fx.majorOnly = true;
        fx.posted = OptionalInt.of(2);

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post().verdict());
    }

    @Test
    void neverKeepsTheRepositoryLevel() {
        minorRepository(5);
        fx.threshold = OptionalInt.of(0);

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post().verdict());
    }

    /** Review Focus 4: a repository at Blocker is untouched in round four, and no round line is written. */
    @Test
    void aRepositoryAtBlockerIsUntouchedInRoundFour() {
        fx.majorOnly = true;
        fx.posted = OptionalInt.of(3);

        ActionCommand.PostComments post = post();

        assertEquals(ReviewVerdict.APPROVE, post.verdict());
        assertFalse(post.findings().summary().contains("**Round"), post.findings().summary());
        assertTrue(fx.timelineLines.contains("ReviewVerdictDecided verdict:APPROVE · assessment:APPROVE · no_open_blockers"),
                fx.timelineLines.toString());
    }

    /** Review Focus 3: a round that cannot be read keeps the repository's level. */
    @Test
    void anUnreadableRoundKeepsTheRepositoryLevel() {
        minorRepository(0);
        fx.posted = OptionalInt.empty();

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post().verdict());
    }

    /** Review of PR #531: the summary's own count failing never stops the post; the line goes without a count. */
    @Test
    void anUnreadableSummaryCountStillPosts() {
        minorRepository(2);
        fx.unreadableAt = BlockApprovalAt.MINOR;

        ActionCommand.PostComments post = post();

        assertEquals(ReviewVerdict.APPROVE, post.verdict());
        assertTrue(post.findings().summary().startsWith("**Round 3.** From round 3 only findings at Major and above "
                + "block this pull request.\n\n"), post.findings().summary());
    }

    @Test
    void theRoundLineCountsWhatNoLongerBlocks() {
        assertEquals("**Round 4.** From round 3 only findings at Major and above block this pull request.\n\n",
                ReviewPostSettings.roundLine(new dev.codespire.contract.review.ReviewRound(4, 3), 0));
        assertTrue(ReviewPostSettings.roundLine(new dev.codespire.contract.review.ReviewRound(4, 3), 2)
                .contains("; 2 open findings below Major do not."));
    }
}
