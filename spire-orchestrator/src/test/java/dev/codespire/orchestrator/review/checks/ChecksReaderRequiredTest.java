package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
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
 * The wait reads through the reviewer's real read-only wrapper: a required check that passed beside an optional one
 * still pending reads green, and the whole read is never made (review of PR artyomsv/code-spire#544).
 */
class ChecksReaderRequiredTest {

    private static final String REVIEW_ID = "review::TEST-owner/TEST-repo#42";
    private static final ChecksWait WAIT = new ChecksWait(REVIEW_ID, UUID.randomUUID(), HEAD, 1, false, Instant.EPOCH,
            ChecksWait.Stage.WAITING, null);
    private static final CheckSummary STUCK = new CheckSummary(Checks.PENDING, 1, 2, List.of());

    /** A forge that marks {@code required} and refuses a whole read when it is non-null. */
    private static PullRequestLander forge(CheckSummary required) {
        return new PullRequestLander() {
            @Override public boolean available() { return true; }

            @Override public LandState read(RepoRef repo, long pullRequest) {
                if (required != null) throw new AssertionError("the whole read is not needed");
                return pullRequest(HEAD, STUCK);
            }

            @Override public LandState readState(RepoRef repo, long pullRequest) { return pullRequest(HEAD, null); }

            @Override public CheckSummary requiredChecks(RepoRef repo, long pullRequest, String head) { return required; }
        };
    }

    private static ChecksReader reader(PullRequestLander forge) {
        ScmProvider provider = new ScmProvider(UUID.randomUUID(), "reviewer", "github", "https://api.github.com",
                "bearer", null, "TEST-secret", "TEST-bot", true, List.of(), null, null, ProviderRole.REVIEWER);
        ChecksReader reader = new ChecksReader();
        reader.providers = new ReviewProviderResolver() {
            @Override public Optional<ScmProvider> resolveForReview(String reviewId) { return Optional.of(provider); }
        };
        reader.clients = new ProviderClients() {
            @Override public PullRequestLander pullRequestReader(ScmProvider ignored) { return new ReadOnlyLander(forge); }
        };
        return reader;
    }

    @Test
    void aRequiredGreenCheckBesideAPendingOptionalOneReadsGreen() {
        CheckSummary requiredGreen = new CheckSummary(Checks.PASSED, 1, 1, List.of());
        assertEquals(ChecksVerdict.Kind.GREEN, reader(forge(requiredGreen)).read(WAIT).kind());
    }

    @Test
    void nothingRequiredReadsEveryCheckAsBefore() {
        assertEquals(ChecksVerdict.Kind.PENDING, reader(forge(null)).read(WAIT).kind());
    }
}
