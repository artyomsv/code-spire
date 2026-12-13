package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ReadOnlyLander;
import dev.codespire.orchestrator.provider.ReviewProviderResolver;
import dev.codespire.orchestrator.provider.ScmProvider;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static dev.codespire.orchestrator.review.checks.ChecksWaitDecisionTest.HEAD;
import static dev.codespire.orchestrator.review.checks.ChecksWaitDecisionTest.pullRequest;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The wait reads through the reviewer's real read-only wrapper: when the forge marks checks required only those count,
 * otherwise every check does (review of PR artyomsv/code-spire#544).
 */
class ChecksReaderRequiredTest {

    private static final ChecksWait WAIT = new ChecksWait("review::TEST-owner/TEST-repo#42", UUID.randomUUID(), HEAD, 1,
            false, Instant.EPOCH, ChecksWait.Stage.WAITING, null);
    private static final CheckSummary GREEN = new CheckSummary(Checks.PASSED, 1, 1, List.of());
    /** Every check, with an optional one red: the opposite verdict, so a test sees which read was counted. */
    private static final CheckSummary OPTIONAL_RED = new CheckSummary(Checks.FAILED, 2, 2,
            List.of(new FailedCheck("TEST-lint", "failure", "", "", List.of())));

    private static ChecksVerdict.Kind read(CheckSummary required, CheckSummary every) {
        ScmProvider provider = new ScmProvider(UUID.randomUUID(), "reviewer", "github", "https://example.invalid",
                "bearer", null, "TEST-secret", "TEST-bot", true, List.of(), null, null, ProviderRole.REVIEWER);
        ChecksReader reader = new ChecksReader();
        reader.providers = new ReviewProviderResolver() {
            @Override public Optional<ScmProvider> resolveForReview(String reviewId) { return Optional.of(provider); }
        };
        reader.clients = new ProviderClients() {
            @Override public PullRequestLander pullRequestReader(ScmProvider ignored) {
                return new ReadOnlyLander(new Forge(required, every));
            }
        };
        return reader.read(WAIT).kind();
    }

    /** A forge whose required checks and whole list are given; null when it marks none required. */
    private record Forge(CheckSummary required, CheckSummary every) implements PullRequestLander {
        @Override public boolean available() { return true; }

        @Override public LandState read(RepoRef repo, long number) { return pullRequest(HEAD, every); }

        @Override public LandState readRequired(RepoRef repo, long number, String head) {
            return required == null ? null : pullRequest(HEAD, required);
        }
    }

    @Test
    void onlyTheRequiredChecksCountWhenTheForgeMarksSome() {
        assertEquals(ChecksVerdict.Kind.GREEN, read(GREEN, OPTIONAL_RED));
    }

    @Test
    void everyCheckCountsWhenTheForgeMarksNone() {
        assertEquals(ChecksVerdict.Kind.RED, read(null, OPTIONAL_RED));
        assertEquals(ChecksVerdict.Kind.GREEN, read(null, GREEN));
    }

    /** A required list cut short that held nothing yet is not a head without checks: the grace read must not start it. */
    @Test
    void anIncompleteListWithNothingToCountYetIsPending() {
        CheckSummary cutShort = new CheckSummary(Checks.NOT_CODE, 0, 0,
                List.of(new FailedCheck("check history", ChecksVerdict.HISTORY_INCOMPLETE, "", "", List.of())));
        assertEquals(ChecksVerdict.Kind.PENDING, read(cutShort, GREEN));
    }
}
