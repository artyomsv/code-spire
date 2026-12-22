package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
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

    @Test
    void anotherHeadsConflictSaysNothing() {
        assertNull(ChecksVerdict.of(pullRequest("b".repeat(40), false, "dirty"), HEAD).merge());
    }

    private static LandState pullRequest(String head, Boolean mergeable, String state) {
        return new LandState("open", false, null, null, head, "TEST-feature", "main", TIP, mergeable, state,
                new CheckSummary(Checks.PENDING, 0, 1, List.of()));
    }
}
