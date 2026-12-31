package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a read of a waiting head says about merging it: a conflict, none, or not known yet. */
class MergeStateTest {

    private static final String HEAD = "a".repeat(40);
    private static final String TIP = "c".repeat(40);

    @Test
    void aConflictCarriesTheBaseToMerge() {
        ChecksVerdict verdict = ChecksVerdict.of(pullRequest(HEAD, false, "dirty"), HEAD);
        assertTrue(verdict.conflicting());
        assertEquals(new MergeState(true, "main", TIP), verdict.merge());
    }

    @Test
    void aMergeablePullRequestIsNoConflict() {
        ChecksVerdict verdict = ChecksVerdict.of(pullRequest(HEAD, true, null), HEAD);
        assertFalse(verdict.conflicting());
        assertEquals(new MergeState(false, "main", TIP), verdict.merge());
    }

    /** GitHub works the answer out after it is asked: until then it is neither, so nothing starts and nothing is erased. */
    @Test
    void anAnswerNotWorkedOutYetIsUnknown() {
        assertNull(ChecksVerdict.of(pullRequest(HEAD, null, "unknown"), HEAD).merge());
    }

    /** Nothing ends the wait yet, and a repair of the conflict still needs what failed. */
    @Test
    void aPendingReadKeepsTheChecksThatFailedSoFar() {
        FailedCheck failed = new FailedCheck("TEST-build", "failure", null, null, List.of());
        LandState pullRequest = new LandState("open", false, null, null, HEAD, "TEST-feature", "main", TIP, false, "dirty",
                new CheckSummary(Checks.PENDING, 1, 2, List.of(failed)));
        ChecksVerdict verdict = ChecksVerdict.of(pullRequest, HEAD);
        assertEquals(ChecksVerdict.Kind.PENDING, verdict.kind());
        assertEquals(List.of(), verdict.failed());
        assertEquals(List.of(failed), verdict.red());
    }

    @Test
    void aDescribedFailurePinsOnlyTheObservedHeadWithoutClaimingAConflict() {
        FailedCheck status = new FailedCheck("external", "failure", "TEST reason", null, List.of()).asCommitStatus();
        LandState pull = new LandState("open", false, null, null, HEAD, "feature", "release", TIP, true, "clean",
                new CheckSummary(Checks.FAILED, 1, 1, List.of(status)));
        ChecksVerdict verdict = ChecksVerdict.of(pull, HEAD);
        assertTrue(verdict.needsBase());
        assertFalse(verdict.conflicting());
        assertEquals(new MergeState(false, "release", TIP), verdict.merge());
        assertFalse(ChecksVerdict.of(pull, TIP).needsBase());
        assertNull(ChecksVerdict.of(pull, TIP).merge());
    }

    @Test
    void onlyAFullCommitCanBeMerged() {
        assertFalse(new MergeState(false, " ", TIP).repairable());
        assertFalse(new MergeState(false, null, TIP).repairable());
        assertTrue(new MergeState(true, "main", TIP).repairable());
        assertFalse(new MergeState(true, "main", "").repairable());
        assertFalse(new MergeState(true, "main", null).repairable());
        assertFalse(new MergeState(true, "main", "c".repeat(39) + "`").repairable());
    }

    @Test
    void anotherHeadsConflictSaysNothing() {
        assertNull(ChecksVerdict.of(pullRequest("b".repeat(40), false, "dirty"), HEAD).merge());
    }

    private static LandState pullRequest(String head, Boolean mergeable, String state) {
        return new LandState("open", false, null, null, head, "TEST-feature", "main", TIP, mergeable, state,
                new CheckSummary(Checks.PENDING, 0, 1, List.of()));
    }
}
