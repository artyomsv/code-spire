package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.scm.CheckLogStream.Attempt;
import dev.codespire.contract.scm.CheckLogStream.Result;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import dev.codespire.secrets.SecretScrub;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

import static dev.codespire.orchestrator.work.WorkReviewChecksTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CheckLogProgressTest {
    private final WorkReviewCheckRead.Ask ask = new WorkReviewCheckRead.Ask(REPO, HEAD, List.of(FAIL),
            SecretScrub.none(), Duration.ofSeconds(20), LOG_KIB, CheckScope.ALL);
    private final long deadline = System.nanoTime() + ask.budget().toNanos();
    private final CheckLogProgress progress = new CheckLogProgress(ask, deadline);

    private Attempt<CheckLogScan.Result> failed(String name) {
        Attempt<CheckLogScan.Result> attempt = progress.start();
        byte[] chunk = (name + " FAILED" + FAILED_STEP).getBytes(StandardCharsets.UTF_8);
        attempt.accept(chunk, chunk.length);
        return attempt;
    }

    @Test void zeroByteAttemptsCannotSupplyTimeoutEvidence() {
        assertNull(progress.start().finish(Stop.TIME));
        progress.start();
        assertNull(progress.timeout().value());
    }

    @Test void cancelledRetryKeepsFirstOnTieAndRejectsLateCallbacks() {
        failed("FirstTest").finish(Stop.TIME);
        Attempt<CheckLogScan.Result> second = failed("OtherTest");
        Result<CheckLogScan.Result> frozen = progress.timeout();
        assertEquals(List.of("FirstTest FAILED"), frozen.value().direct().tests());
        byte[] late = ("LateTest FAILED" + FAILED_STEP).getBytes(StandardCharsets.UTF_8);
        second.accept(late, late.length);
        assertNull(second.finish(Stop.EOF));
        assertSame(frozen, progress.publish(Result.unavailable()));
        assertSame(frozen, progress.timeout());
    }

    @Test void postCallTimeoutRecoversOnlyTheLongerAttempt() throws InterruptedException {
        failed("OneTest").finish(Stop.TIME);
        failed("SecondTest");
        CheckRead<CheckLogScan.Result> read = new CheckRead<>(new CheckRead.Name("log", "TEST-job"),
                CompletableFuture.failedFuture(new TimeoutException()),
                new CheckRead.Recovery<>(null, () -> progress.timeout().value()));
        assertEquals(List.of("SecondTest FAILED"), read.await(deadline).direct().tests());
    }

    @Test void completedDownloadKeepsVerifiedFactsOutsideTheRecoveryChunk() throws Exception {
        var required = new WorkReviewCheckRead.Ask(REPO, HEAD, List.of(FAIL), SecretScrub.none(),
                ask.budget(), LOG_KIB, CheckScope.REQUIRED);
        CheckLogProgress log = new CheckLogProgress(required, deadline);
        var attempt = log.start();
        var paths = RelatedCheckFacts.from(List.of("EarlyTest.java"));
        byte[] first = ("EarlyTest FAILED" + FAILED_STEP).getBytes(StandardCharsets.UTF_8);
        attempt.accept(first, first.length);
        Thread verifier = Thread.ofVirtual().start(() -> {
            try {
                log.verify(paths);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            // The verifier waits for the next chunk only after committing the first.
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
                while (verifier.getState() != Thread.State.TIMED_WAITING) Thread.sleep(1);
            });
            byte[] noise = ("UnknownTest FAILED\nOtherTest FAILED\n".repeat(150) + FAILED_STEP)
                    .getBytes(StandardCharsets.UTF_8);
            attempt.accept(noise, noise.length);
            attempt.accept(noise, noise.length);
            var done = attempt.finish(Stop.EOF);
            log.publish(new Result<>(Stop.EOF, OptionalLong.of(first.length + 2L * noise.length), done));
            assertEquals(List.of("EarlyTest FAILED"), log.timeout().value().verifiedSnapshot(paths).tests());
        } finally {
            verifier.interrupt();
            verifier.join();
        }
    }

    @Test void completedAnswerSurvivesCancellationOfAWaitingSearch() {
        Result<CheckLogScan.Result> done = new Result<>(Stop.EOF, OptionalLong.of(80),
                failed("EarlyTest").finish(Stop.EOF));
        progress.publish(done);
        assertSame(done, progress.timeout());
    }
}
