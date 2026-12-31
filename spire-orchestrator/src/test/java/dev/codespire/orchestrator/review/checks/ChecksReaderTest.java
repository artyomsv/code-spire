package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.contract.port.PullRequestLander.ReviewRead;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ReadOnlyLander;
import dev.codespire.orchestrator.provider.ReviewProviderResolver;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.readmodel.CheckCounts;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static dev.codespire.orchestrator.review.checks.ChecksWaitDecisionTest.HEAD;
import static dev.codespire.orchestrator.review.checks.ChecksWaitDecisionTest.pullRequest;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The wait reads through the reviewer's real read-only wrapper: the checks the forge says a review waits for, not the
 * land path's every check (review of PR artyomsv/code-spire#544).
 */
class ChecksReaderTest {

    private static final ChecksWait WAIT = new ChecksWait("review::TEST-owner/TEST-repo#42", UUID.randomUUID(), HEAD, 1,
            false, Instant.EPOCH, ChecksWait.Stage.WAITING, null);
    private static final CheckSummary GREEN = new CheckSummary(Checks.PASSED, 1, 1, List.of());
    /** Every check, an optional one red: the opposite verdict, so a test sees which read was counted. */
    private static final CheckSummary OPTIONAL_RED = new CheckSummary(Checks.FAILED, 2, 2,
            List.of(new FailedCheck("TEST-lint", "failure", "", "", List.of())));

    private static ChecksVerdict read(PullRequestLander forge) {
        return read(forge, CheckScope.REQUIRED);
    }

    private static ChecksVerdict read(PullRequestLander forge, CheckScope chosen) {
        return reader(forge, new AtomicReference<>(chosen)).read(WAIT);
    }

    /** A reader whose repository setting is {@code setting} at the moment it is asked. */
    private static ChecksReader reader(PullRequestLander forge, AtomicReference<CheckScope> setting) {
        ScmProvider provider = new ScmProvider(UUID.randomUUID(), "reviewer", "github", "https://example.invalid",
                "bearer", null, "TEST-secret", "TEST-bot", true, List.of(), null, null, ProviderRole.REVIEWER);
        ChecksReader reader = new ChecksReader();
        reader.providers = new ReviewProviderResolver() {
            @Override public Optional<ScmProvider> resolveForReview(String reviewId) { return Optional.of(provider); }
        };
        reader.clients = new ProviderClients() {
            @Override public PullRequestLander pullRequestReader(ScmProvider ignored) { return new ReadOnlyLander(forge); }
        };
        reader.setting = new StartReviewSetting() {
            @Override public CheckScope checkScope(UUID repositoryId) {
                assertEquals(WAIT.repositoryId(), repositoryId);
                return setting.get();
            }
        };
        return reader;
    }

    /** A forge that tells the checks a review waits for apart from every check. */
    private record Forge(CheckSummary forReview) implements PullRequestLander {
        @Override public boolean available() { return true; }

        @Override public LandState read(RepoRef repo, long number) { return pullRequest(HEAD, OPTIONAL_RED); }

        @Override public ReviewChecks readForReview(ReviewRead read) {
            return new ReviewChecks(pullRequest(read.head(), forReview), read.scope(), List.of());
        }
    }

    /** The repository's choice is what the forge is asked, every read; the set it counted is what the list says. */
    @Test
    void theRepositorysChoiceIsAskedAndTheCountedSetKept() {
        AtomicReference<CheckScope> asked = new AtomicReference<>();
        ChecksVerdict verdict = read(new PullRequestLander() {
            @Override public boolean available() { return true; }

            @Override public ReviewChecks readForReview(ReviewRead read) {
                asked.set(read.scope());
                return new ReviewChecks(pullRequest(read.head(), new CheckSummary(Checks.PENDING, 1, 2, List.of())),
                        CheckScope.ALL, List.of("TEST-kubernetes arm, cilium"));
            }
        }, CheckScope.ALL);
        assertEquals(CheckScope.ALL, asked.get());
        assertEquals(ChecksVerdict.Kind.PENDING, verdict.kind());
        assertEquals(new CheckCounts(1, 0, 2, CheckScope.ALL), verdict.counts());
        assertEquals(List.of("TEST-kubernetes arm, cilium"), verdict.missing());
    }

    /** A forge that records the set it is asked for and counts it, calling {@code during} inside each read. */
    private static PullRequestLander recording(List<CheckScope> asked, Runnable during) {
        return new PullRequestLander() {
            @Override public boolean available() { return true; }

            @Override public ReviewChecks readForReview(ReviewRead read) {
                asked.add(read.scope());
                during.run();
                // Pending: only a verdict that keeps waiting carries counts, and the counts carry the set.
                return new ReviewChecks(pullRequest(read.head(), new CheckSummary(Checks.PENDING, 0, 1, List.of())),
                        read.scope(), List.of());
            }
        };
    }

    /** One reader, two reads, the setting changed between them: each read asks the setting of its own moment. */
    @Test
    void everyReadAsksTheSettingAsItIsThen() {
        AtomicReference<CheckScope> setting = new AtomicReference<>(CheckScope.REQUIRED);
        List<CheckScope> asked = new ArrayList<>();
        ChecksReader reader = reader(recording(asked, () -> { }), setting);
        reader.read(WAIT);
        setting.set(CheckScope.ALL);
        assertEquals(CheckScope.ALL, reader.read(WAIT).counts().scope());
        assertEquals(List.of(CheckScope.REQUIRED, CheckScope.ALL), asked);
    }

    /** A save that lands while the forge answers is read again in the new setting: the old verdict never counts. */
    @Test
    void aSaveDuringTheReadIsReadAgainInTheNewSetting() {
        AtomicReference<CheckScope> setting = new AtomicReference<>(CheckScope.REQUIRED);
        List<CheckScope> asked = new ArrayList<>();
        ChecksVerdict verdict = reader(recording(asked, () -> setting.set(CheckScope.ALL)), setting).read(WAIT);
        assertEquals(List.of(CheckScope.REQUIRED, CheckScope.ALL), asked);
        assertEquals(CheckScope.ALL, verdict.counts().scope());
    }

    /** A read of another head says nothing about this one's missing checks. */
    @Test
    void anotherHeadsMissingChecksAreNotThisOnes() {
        ChecksVerdict verdict = read(new PullRequestLander() {
            @Override public boolean available() { return true; }

            @Override public ReviewChecks readForReview(ReviewRead read) {
                return new ReviewChecks(pullRequest("c".repeat(40), GREEN), read.scope(), List.of("TEST-build"));
            }
        });
        assertEquals(ChecksVerdict.Kind.PENDING, verdict.kind());
        assertEquals(List.of(), verdict.missing());
    }

    @Test
    void theChecksForTheReviewAreCountedNotEveryCheck() {
        ChecksVerdict verdict = read(new Forge(GREEN));
        assertEquals(ChecksVerdict.Kind.GREEN, verdict.kind());
        assertEquals(CheckScope.REQUIRED, verdict.counts().scope());
    }

    @Test
    void aForgeWithNoSuchNotionCountsEveryCheck() {
        assertEquals(ChecksVerdict.Kind.RED, read(new PullRequestLander() {
            @Override public boolean available() { return true; }

            @Override public LandState read(RepoRef repo, long number) { return pullRequest(HEAD, OPTIONAL_RED); }
        }).kind());
    }

    /** A list cut short that held nothing to count is not a head without checks: the grace read must not start it. */
    @Test
    void anIncompleteListWithNothingToCountYetIsPending() {
        assertEquals(ChecksVerdict.Kind.PENDING, read(new Forge(new CheckSummary(Checks.NOT_CODE, 0, 0,
                List.of(new FailedCheck("check history", ChecksVerdict.HISTORY_INCOMPLETE, "", "", List.of()))))).kind());
    }

    private static final class ForgeFault extends RuntimeException implements ScmApiException {
        private final int status;

        private ForgeFault(int status) { this.status = status; }

        @Override public int status() { return status; }

        @Override public String reason() { return "TEST-FAULT"; }
    }

    @Test
    void anUnreadableHeadGivesTheForgesOwnReason() {
        ChecksVerdict verdict = read(new PullRequestLander() {
            @Override public boolean available() { return true; }

            @Override public ReviewChecks readForReview(ReviewRead read) {
                throw new ForgeFault(200);
            }
        });
        assertEquals(ChecksVerdict.Kind.UNREADABLE, verdict.kind());
        assertEquals("TEST-FAULT", verdict.reason());
        assertFalse(verdict.lasting());
    }

    /** The adapter wraps a refused requirements read, so the cause is looked at too. */
    @Test
    void aRefusedReadIsLasting() {
        ChecksVerdict verdict = read(new PullRequestLander() {
            @Override public boolean available() { return true; }

            @Override public ReviewChecks readForReview(ReviewRead read) {
                throw new IllegalStateException("TEST-wrapped", new ForgeFault(403));
            }
        });
        assertEquals(ChecksVerdict.Kind.UNREADABLE, verdict.kind());
        assertTrue(verdict.lasting());
    }

    @Test
    void aRedVerdictCarriesTheChecksTheGateCounted() {
        assertEquals(OPTIONAL_RED.failed(), read(new Forge(OPTIONAL_RED)).askedIn(CheckScope.ALL).red());
    }
}
