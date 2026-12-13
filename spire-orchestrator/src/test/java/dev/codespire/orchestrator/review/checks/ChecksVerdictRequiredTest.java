package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.codespire.orchestrator.review.checks.ChecksWaitDecisionTest.HEAD;
import static dev.codespire.orchestrator.review.checks.ChecksWaitDecisionTest.pullRequest;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The review waits for the checks its target branch requires, when it requires any (2026-12-13). */
class ChecksVerdictRequiredTest {

    private static final CheckSummary STUCK = new CheckSummary(Checks.PENDING, 1, 2, List.of());
    private static final CheckSummary REQUIRED_GREEN = new CheckSummary(Checks.PASSED, 1, 1, List.of());

    @Test
    void requiredGreenIsGreenWhileANotRequiredCheckIsStuck() {
        LandState read = pullRequest(HEAD, STUCK);
        assertEquals(ChecksVerdict.Kind.PENDING, ChecksVerdict.of(read, HEAD).kind(), "every check: held");
        assertEquals(ChecksVerdict.Kind.GREEN, ChecksVerdict.of(read, REQUIRED_GREEN, HEAD).kind());
    }

    @Test
    void nothingRequiredCountsEveryCheckAsBefore() {
        assertEquals(ChecksVerdict.Kind.PENDING, ChecksVerdict.of(pullRequest(HEAD, STUCK), null, HEAD).kind());
    }

    @Test
    void aRequiredCheckStillRunningHolds() {
        CheckSummary running = new CheckSummary(Checks.PENDING, 0, 1, List.of());
        assertEquals(ChecksVerdict.Kind.PENDING,
                ChecksVerdict.of(pullRequest(HEAD, REQUIRED_GREEN), running, HEAD).kind());
    }

    @Test
    void aRedCheckNobodyRequiresNoLongerSkipsTheReview() {
        CheckSummary optionalRed = new CheckSummary(Checks.FAILED, 2, 2,
                List.of(new FailedCheck("TEST-lint", "failure", "", "", List.of())));
        assertEquals(ChecksVerdict.Kind.GREEN, ChecksVerdict.of(pullRequest(HEAD, optionalRed), REQUIRED_GREEN, HEAD)
                .kind());
    }
}
