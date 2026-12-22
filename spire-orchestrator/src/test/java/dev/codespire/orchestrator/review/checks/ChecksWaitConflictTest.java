package dev.codespire.orchestrator.review.checks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a conflict with the base does to a wait for checks (artyomsv/code-spire#664). */
class ChecksWaitConflictTest extends ChecksWaitFixture {

    private static final MergeState CONFLICT = new MergeState(true, "TEST-main", "c".repeat(40));
    private static final long TIMEOUT = ChecksWaitDecision.TIMEOUT.toSeconds();

    /** Every start that is not green, however late the conflict was found: the factory gets one chance first. */
    @ParameterizedTest
    @EnumSource(value = ChecksVerdict.Kind.class, names = {"NO_CHECKS", "PENDING", "UNREADABLE"})
    void aConflictJustFoundHoldsTheStart(ChecksVerdict.Kind kind) {
        verdict = new ChecksVerdict(kind, List.of()).withMerge(CONFLICT);
        waits.startWaiting(waitOn(HEAD, 5));
        conflictJustFound = true;
        resolver().resolve(waitOn(HEAD, TIMEOUT));
        assertTrue(fetches().isEmpty());
        assertEquals(List.of(CONFLICT), merges);
        conflictJustFound = false;
        resolver().resolve(waitOn(HEAD, TIMEOUT));
        assertEquals(1, fetches().size());
    }

    /** GitHub works a merge out only once it is asked, so the first answer often says nothing. */
    @Test
    void aHeadWithoutChecksIsAskedAgainWhileItsConflictIsNotKnown() {
        long grace = ChecksWaitDecision.GRACE.toSeconds();
        verdict = new ChecksVerdict(ChecksVerdict.Kind.NO_CHECKS, List.of());
        waits.startWaiting(waitOn(HEAD, 5));
        mergeAskedAgain = true;
        resolver().resolve(waitOn(HEAD, grace));
        assertTrue(fetches().isEmpty());
        mergeAskedAgain = false;
        resolver().resolve(waitOn(HEAD, grace));
        assertEquals(1, fetches().size(), "the answer never came");
    }

    @Test
    void aHeadWithoutChecksThatCanMergeStartsAtOnce() {
        verdict = new ChecksVerdict(ChecksVerdict.Kind.NO_CHECKS, List.of()).withMerge(new MergeState(false, "TEST-main", "c".repeat(40)));
        waits.startWaiting(waitOn(HEAD, 5));
        mergeAskedAgain = true;
        resolver().resolve(waitOn(HEAD, ChecksWaitDecision.GRACE.toSeconds()));
        assertEquals(1, fetches().size());
    }

    @Test
    void greenChecksStartTheReviewOfAConflictingHead() {
        verdict = new ChecksVerdict(ChecksVerdict.Kind.GREEN, List.of()).withMerge(CONFLICT);
        waits.startWaiting(waitOn(HEAD, 5));
        conflictJustFound = true;
        mergeAskedAgain = true;
        resolver().resolve(waitOn(HEAD, 5));
        assertEquals(1, fetches().size());
    }

    /** The read says nothing of a conflict, as when the forge times out: the repair still replaces this head. */
    @Test
    void noReviewStartsOnTheHeadARepairReplaces() {
        verdict = ChecksVerdict.unreadable("TEST-timeout");
        waits.startWaiting(waitOn(HEAD, 5));
        repairing = HEAD;
        resolver().resolve(waitOn(HEAD, TIMEOUT));
        assertTrue(fetches().isEmpty());
        repairing = null;
        resolver().resolve(waitOn(HEAD, TIMEOUT));
        assertEquals(1, fetches().size());
    }

    @Test
    void theHeadARepairPushedIsReviewed() {
        verdict = new ChecksVerdict(ChecksVerdict.Kind.GREEN, List.of()).withMerge(CONFLICT);
        waits.startWaiting(waitOn(HEAD, 5));
        repairing = NEXT_HEAD;
        resolver().resolve(waitOn(HEAD, 5));
        assertEquals(1, fetches().size());
    }
}
