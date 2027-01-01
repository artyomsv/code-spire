package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.DiffSource.RelatedJob;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Attempt;
import dev.codespire.contract.scm.CheckLogStream.Request;
import dev.codespire.contract.scm.CheckLogStream.Result;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.WorkReviewChecks.Evidence;
import dev.codespire.orchestrator.work.WorkReviewRelatedTest.Required;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

import static dev.codespire.orchestrator.work.CheckLogOmissionsTest.*;
import static dev.codespire.orchestrator.work.WorkReviewChecks.Outcome.*;
import static dev.codespire.orchestrator.work.WorkReviewChecksTest.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkReviewCheckTimeoutTest {
    private static final String TIME = "Log was not read to the end because the time limit expired.";
    private static final String PREFIX = "EarlyTest FAILED" + FAILED_STEP + "UnconfirmedTest FAILED\n";
    private static final Duration BUDGET = Duration.ofMillis(500);

    private static void send(Attempt<?> attempt, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < bytes.length; i += CheckLogStream.CHUNK_BYTES) {
            byte[] chunk = Arrays.copyOfRange(bytes, i, Math.min(bytes.length, i + CheckLogStream.CHUNK_BYTES));
            attempt.accept(chunk, chunk.length);
        }
    }

    private static class Expiring extends Required {
        String prefix = PREFIX;

        Expiring() {
            scope = CheckScope.ALL;
            held = List.of(FAIL);
            logBody = new Body("LocatedTest FAILED");
        }

        @Override public <T> Result<T> streamCheckLog(Request request, Supplier<Attempt<T>> attempts) {
            if (!"1".equals(request.check().logRef())) return super.streamCheckLog(request, attempts);
            Attempt<T> attempt = attempts.get();
            send(attempt, prefix);
            return end(attempt, attempts);
        }

        <T> Result<T> end(Attempt<T> attempt, Supplier<Attempt<T>> attempts) {
            return new Result<>(Stop.TIME, OptionalLong.of(900_000), attempt.finish(Stop.TIME));
        }
    }

    @Test void aTimedOutDependencyCannotCoverTheSummary() {
        Expiring source = new Expiring();
        related(source);
        source.scope = CheckScope.ALL;
        source.held = List.of(source.held.getFirst(), annotated("test-1", "1", "11"));
        var evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertEquals(2, evidence.targets().size());
        assertTrue(evidence.targets().getFirst().blocking());
        assertEquals("EarlyTest FAILED\n" + TIME, evidence.targets().getLast().message());
    }

    @Test void timeoutCountsOnlyConfirmedNamesAndKeepsBothNotices() {
        Expiring source = new Expiring();
        source.prefix = NINETEEN + "PendingTest FAILED\n";
        Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertTrue(WorkReviewFixPrompt.checks(evidence.targets()).contains(failures(16) + "\n" + OMITTED + "\n" + TIME));
    }

    private static final class Stalled extends Expiring {
        final CountDownLatch closed = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch returned = new CountDownLatch(1);

        @Override <T> Result<T> end(Attempt<T> attempt, Supplier<Attempt<T>> attempts) {
            try {
                Thread.sleep(Duration.ofMinutes(1));
                throw new AssertionError("Log was never interrupted");
            } catch (InterruptedException cancelled) {
                closed.countDown();
            }
            try {
                release.await(2, TimeUnit.SECONDS);
                send(attempt, "LateTest FAILED" + FAILED_STEP);
                return new Result<>(Stop.EOF, OptionalLong.of(200), attempt.finish(Stop.EOF));
            } catch (InterruptedException cancelled) {
                return Result.unavailable();
            } finally {
                returned.countDown();
            }
        }

        Evidence boundedRead() throws InterruptedException {
            try {
                Evidence evidence = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> read(BUDGET));
                assertTrue(closed.await(1, TimeUnit.SECONDS));
                return evidence;
            } finally {
                release.countDown();
                assertTrue(returned.await(3, TimeUnit.SECONDS));
            }
        }
    }

    @Test void terminalBodyExpiryKeepsOnlyConfirmedStepsEvenWithADeclaredOversize() {
        Evidence evidence = new Expiring().read();
        assertReady(evidence);
        assertEquals("EarlyTest FAILED\n" + TIME, evidence.targets().getFirst().message());
    }

    @Test void sharedDeadlineFreezesAConfirmedStepAndIgnoresLateEof() throws InterruptedException {
        Evidence evidence = new Stalled().boundedRead();
        assertReady(evidence);
        String prompt = WorkReviewFixPrompt.checks(evidence.targets());
        assertTrue(prompt.contains("build\nEarlyTest FAILED\n" + TIME));
        assertFalse(prompt.contains("UnconfirmedTest"));
        assertFalse(prompt.contains("LateTest"));
    }

    private static void assertReady(Evidence evidence) {
        assertEquals(READY, evidence.outcome());
        assertFalse(evidence.retryable());
        assertNull(evidence.logs());
        assertTrue(repair(evidence).startsAt(WorkReviewCheckRepair.Place.FREE));
    }

    private static WorkReviewCheckRepair repair(Evidence evidence) {
        return new WorkReviewCheckRepair("review", evidence, false, null, WorkReviewCheckRepair.Cause.CHECKS_FAILED);
    }

    @Test void aStallBeforeConfirmationCannotEnableWholeLogFallback() throws InterruptedException {
        Stalled source = new Stalled();
        source.prefix = "UnconfirmedTest FAILED\n";
        Evidence evidence = source.boundedRead();
        assertInsufficient(evidence);
        assertEquals(CheckDiagnostics.UNAVAILABLE + "\n" + TIME, evidence.targets().getFirst().message());
    }

    @Test void expiryBeforeAnyBodyWarnsBesideAnAnnotation() {
        Fake source = new Fake() {
            @Override public <T> Result<T> streamCheckLog(Request request, Supplier<Attempt<T>> attempts) {
                return new Result<>(Stop.TIME, OptionalLong.empty(), null);
            }
        };
        source.held = List.of(annotated("build", "1", "11"));
        source.annotations = List.of(new CheckAnnotation("Example.java", 7));
        Evidence evidence = source.read();
        assertReady(evidence);
        assertEquals("Example.java:7 error\n" + TIME, evidence.targets().getFirst().message());
    }

    @Test void stalledBeforeFactsWarnsOnlyUnderItsOwnJob() throws InterruptedException {
        Stalled source = new Stalled();
        source.prefix = "";
        source.held = List.of(FAIL, annotated("other", "2", null));
        Evidence evidence = source.boundedRead();
        assertReady(evidence);
        assertEquals(CheckDiagnostics.UNAVAILABLE + "\n" + TIME, evidence.targets().getFirst().message());
        assertEquals("LocatedTest FAILED", evidence.targets().getLast().message());
        assertFalse(WorkReviewFixPrompt.hasEvidence(evidence.targets().getFirst()));
    }

    @Test void relatedStallVerifiesConfirmedFactsAndDoesNotPublishPendingOnes() throws InterruptedException {
        Stalled source = new Stalled();
        related(source);
        String noise = ("\nUnknownTest FAILED\n" + "a".repeat(96) + "MissingTest FAILED").repeat(80);
        source.prefix = "WorkGateChannelsIT FAILED" + noise + FAILED_STEP + "Example.java:3 error\n";
        Evidence evidence = source.boundedRead();
        assertReady(evidence);
        String prompt = WorkReviewFixPrompt.checks(evidence.targets());
        assertTrue(prompt.contains("Failed dependency: test-1\nWorkGateChannelsIT FAILED\n" + TIME));
        assertFalse(prompt.contains("UnknownTest"));
        assertFalse(prompt.contains("Example.java"));
    }

    private static void related(Expiring source) {
        source.scope = CheckScope.REQUIRED;
        source.held = List.of(annotated("build", "summary", "summary-run"));
        source.related = new RelatedFailures(List.of(new RelatedJob("test-1", "1", "11", true)), true);
    }

    @Test void relatedWarningAloneCannotLocateWorkButSurvivesBesideAnotherBlocker() {
        Expiring source = new Expiring();
        related(source);
        source.prefix = "WorkGateChannelsIT FAILED\n";
        assertInsufficient(source.read());
        source.held = List.of(source.held.getFirst(), annotated("other", "2", "22"));
        Evidence evidence = source.read();
        assertReady(evidence);
        String prompt = WorkReviewFixPrompt.checks(evidence.targets());
        assertTrue(prompt.contains("Failed dependency: test-1\n" + CheckDiagnostics.UNAVAILABLE + "\n" + TIME));
        assertFalse(prompt.contains("WorkGateChannelsIT"));
    }

    @Test void aLogTimeoutDoesNotCancelAnAnnotationRetry() {
        Expiring source = new Expiring() {
            @Override public List<CheckAnnotation> fetchCheckAnnotations(RepoRef repo, String ref) {
                throw new java.io.UncheckedIOException(new java.io.IOException());
            }
        };
        source.held = List.of(annotated("build", "1", "11"));
        Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertTrue(evidence.retryable());
    }

    private static List<CheckAnnotation> stalledAnnotations() {
        try { Thread.sleep(Duration.ofMinutes(1)); }
        catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
        return List.of();
    }

    @Test void aLogTimeoutCannotMaskAnAnnotationWaitAtTheSharedDeadline() {
        Expiring source = new Expiring() {
            @Override public List<CheckAnnotation> fetchCheckAnnotations(RepoRef repo, String ref) {
                return stalledAnnotations();
            }
        };
        source.held = List.of(annotated("build", "1", "11"));
        Evidence evidence = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> source.read(BUDGET));
        assertEquals(READY, evidence.outcome());
        assertEquals("EarlyTest FAILED\n" + TIME, evidence.targets().getFirst().message());
        assertTrue(evidence.retryable());
    }

    @Test void aTimeoutCannotProveAnExternalCauseOrRemoveAnAggregate() {
        Expiring source = new Expiring();
        source.prefix = "The job exceeded the maximum execution time limit of 60 minutes." + FAILED_STEP;
        assertInsufficient(source.read());
        source.held = List.of(annotated("build", "1", "11"), annotated("other", "2", "22"));
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "22", true)), true);
        Evidence evidence = source.read();
        assertReady(evidence);
        assertEquals(2, evidence.targets().size());
        assertTrue(source.discoveries.isEmpty());
        assertEquals(CheckCause.UNKNOWN, evidence.targets().getFirst().cause());
    }

    private static void assertInsufficient(Evidence evidence) {
        assertEquals(INSUFFICIENT, evidence.outcome());
        assertTrue(evidence.retryable());
        assertFalse(repair(evidence).externalOnly());
        assertFalse(repair(evidence).startsAt(WorkReviewCheckRepair.Place.FREE));
        assertEquals("review_fix_checks_insufficient", repair(evidence).reasonAt(WorkReviewCheckRepair.Place.FREE));
    }

    @Test void successfulRetrySupersedesBothProgressAndTimeout() {
        Expiring source = new Expiring() {
            @Override <T> Result<T> end(Attempt<T> attempt, Supplier<Attempt<T>> attempts) {
                attempt.finish(Stop.TIME);
                Attempt<T> retry = attempts.get();
                send(retry, "NewTest FAILED");
                return new Result<>(Stop.EOF, OptionalLong.of(14), retry.finish(Stop.EOF));
            }
        };
        Evidence evidence = source.read();
        assertEquals("NewTest FAILED", evidence.targets().getFirst().message());
        assertFalse(evidence.retryable());
        assertEquals(new CheckLogNotice(HEAD, LOG_KIB, 1, 0, null), evidence.logs());
    }

    @Test void aStalledAnnotationCannotTurnACompleteLogIntoATimeout() {
        Fake source = new Fake() {
            @Override public List<CheckAnnotation> fetchCheckAnnotations(RepoRef repo, String ref) {
                return stalledAnnotations();
            }
        };
        source.held = List.of(annotated("build", "1", "11"));
        Evidence evidence = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> source.read(BUDGET));
        assertEquals("src/Main.ts:44 error TS2322", evidence.targets().getFirst().message());
        assertEquals(new CheckLogNotice(HEAD, LOG_KIB, 1, 0, null), evidence.logs());
    }
}
