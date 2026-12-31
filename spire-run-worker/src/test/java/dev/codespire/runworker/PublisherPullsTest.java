package dev.codespire.runworker;

import static dev.codespire.runworker.PublisherPulls.Decision.DECLINE;
import static dev.codespire.runworker.PublisherPulls.Decision.FAILED;
import static dev.codespire.runworker.PublisherPulls.Decision.INSPECTION_FAILED;
import static dev.codespire.runworker.PublisherPulls.Decision.PRESENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand.ExecuteWorkRun;
import dev.codespire.contract.command.RunCommand.PublishWorkRun;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.PublisherImages.Fetch;
import dev.codespire.runtime.PublisherImages.Presence;
import io.quarkus.test.junit.QuarkusTest;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Real worker database and executor. Only the daemon and the passage of eleven minutes are simulated. */
@QuarkusTest
class PublisherPullsTest extends HeldBuildCase {
    private static final String IMAGE = "example.invalid/TEST-publisher:one";
    private static final String OTHER = "example.invalid/TEST-publisher:two";

    private final WorkInHand work = new WorkInHand();
    private final CountDownLatch release = new CountDownLatch(1);
    private final Host host = new Host();
    private PublisherPulls pulls;
    private ExecuteWorkRun build;
    private PublishWorkRun first;

    private final class Host implements PublisherImages {
        final List<String> fetched = new CopyOnWriteArrayList<>();
        volatile Presence presence = Presence.ABSENT;
        volatile Fetch outcome = Fetch.PULL_FAILED;

        @Override public Presence inspectPublisherImage(String image) {
            return presence;
        }

        @Override public Fetch fetchPublisherImage(String image) {
            fetched.add(image);
            try {
                assertTrue(release.await(30, TimeUnit.SECONDS));
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return Fetch.INTERRUPTED;
            }
            if (outcome == null) {
                throw new IllegalStateException("TEST-registry-secret");
            }
            return outcome;
        }
    }

    @BeforeEach
    void startWorker() {
        pulls = new PublisherPulls(dataSource, work);
        build = fixture.waiting();
        first = permitOf(build);
    }

    @AfterEach
    void stopWorker() throws InterruptedException {
        release.countDown();
        pulls.stop();
        until(work::isEmpty);
    }

    @Test
    void concurrentDeclinesReturnWhileDockerIsBlockedAndOnlyRegisteredDeliveriesShareItsFailure() throws Exception {
        PublishWorkRun second = permitOf(fixture.waiting());
        assertEquals(DECLINE, pulls.inspect(host, first, IMAGE));
        assertTrue(host.fetched.isEmpty());
        Future<Boolean> one = threads.submit(() -> pulls.decline(host, first, IMAGE));
        Future<Boolean> two = threads.submit(() -> pulls.decline(host, second, IMAGE));
        assertTrue(one.get(5, TimeUnit.SECONDS));
        assertTrue(two.get(5, TimeUnit.SECONDS));
        until(() -> !host.fetched.isEmpty());
        assertTrue(declined.isDeclined(first));
        assertTrue(declined.unreported(UnsentRows.of(List.of(first.runId()))).contains(
                FakeDeclinedPermits.reportOf(first, RunWorkStoreUnavailable.PUBLISHER_IMAGE_PULL)));
        assertFalse(pulls.decline(host, first, IMAGE));
        assertTrue(pulls.decline(host, later(first), IMAGE));
        assertEquals(DECLINE, pulls.inspect(host, later(second), IMAGE));
        release.countDown();
        until(work::isEmpty);

        assertEquals(List.of(IMAGE), host.fetched);
        assertEquals(FAILED, pulls.inspect(host, later(second), IMAGE));
        assertEquals(FAILED, pulls.inspect(host, later(first), IMAGE));
        assertEquals(DECLINE, pulls.inspect(host, permitOf(build), IMAGE));
        assertEquals(DECLINE, pulls.inspect(host, first, OTHER));
    }

    @Test
    void distinctImagesAndRuntimesCanFetchTogether() throws Exception {
        Host another = new Host();
        another.outcome = Fetch.READY;
        PublishWorkRun second = permitOf(fixture.waiting());
        PublishWorkRun third = permitOf(fixture.waiting());
        assertTrue(pulls.decline(host, first, IMAGE));
        assertTrue(pulls.decline(host, second, OTHER));
        assertTrue(pulls.decline(another, third, IMAGE));
        until(() -> host.fetched.size() == 2 && another.fetched.size() == 1);
        assertTrue(host.fetched.containsAll(List.of(IMAGE, OTHER)));
        release.countDown();
        until(work::isEmpty);
        assertEquals(FAILED, pulls.inspect(host, second, OTHER));
        assertEquals(DECLINE, pulls.inspect(another, third, IMAGE));
        assertTrue(pulls.decline(another, later(third), IMAGE));
        until(() -> another.fetched.size() == 2);
    }

    @Test
    void failureSurvivesRestartAndInspectionByAnotherHost() throws Exception {
        host.outcome = Fetch.TIMED_OUT;
        assertTrue(pulls.decline(host, first, IMAGE));
        release.countDown();
        until(() -> pulls.failure(first, IMAGE).isPresent());
        pulls.stop();
        pulls = new PublisherPulls(dataSource, work);
        Host next = new Host();
        PublishWorkRun fresh = later(first);
        assertEquals(FAILED, pulls.inspect(next, fresh, IMAGE));
        assertEquals(Optional.of(Fetch.TIMED_OUT), pulls.failure(fresh, IMAGE));
        assertTrue(pulls.decline(next, fresh, IMAGE));
        assertEquals(FAILED, pulls.inspect(next, later(fresh), IMAGE));
        assertTrue(next.fetched.isEmpty());
        next.presence = Presence.INSPECTION_FAILED;
        assertEquals(INSPECTION_FAILED, pulls.inspect(next, fresh, IMAGE));
        assertEquals(Optional.of(Fetch.TIMED_OUT), pulls.failure(fresh, IMAGE));
        next.presence = Presence.PRESENT;
        assertEquals(PRESENT, pulls.inspect(next, fresh, IMAGE));
        assertEquals(Optional.of(Fetch.TIMED_OUT), pulls.failure(fresh, IMAGE));
    }

    @Test
    void anOldCompletionCannotSettleANewReservationForTheSameDelivery() {
        PublisherPullRows rows = new PublisherPullRows(dataSource);
        UUID old = UUID.randomUUID();
        UUID current = UUID.randomUUID();
        assertEquals(PublisherPullRows.Decline.REGISTERED, rows.decline(first, IMAGE, old));
        PublishWorkRun claimed = later(first);
        assertTrue(publications.claim(claimed));
        assertTrue(rows.restored(claimed, IMAGE, old));
        assertTrue(declined.giveBackUnstarted(claimed));
        PublishWorkRun fresh = later(claimed);
        assertEquals(PublisherPullRows.Decline.REGISTERED, rows.decline(fresh, IMAGE, current));
        PublishWorkRun next = later(fresh);
        assertTrue(publications.claim(next));
        assertFalse(rows.restored(next, IMAGE, old));
        assertFalse(rows.restored(claimed, IMAGE, current));
        rows.complete(old, Fetch.PULL_FAILED);
        assertTrue(rows.failure(fresh, IMAGE).isEmpty());
        rows.complete(current, Fetch.STILL_MISSING);
        rows.complete(current, Fetch.READY);
        assertEquals(Optional.of(Fetch.STILL_MISSING), rows.failure(fresh, IMAGE));
    }

    @Test
    void aLostCompletionHasOneDeadlineAcrossWorkersAndALateSuccessCannotEraseIt() throws Exception {
        host.outcome = Fetch.READY;
        assertTrue(pulls.decline(host, first, IMAGE));
        until(() -> !host.fetched.isEmpty());
        PublisherPulls other = new PublisherPulls(dataSource, work);
        try {
            Host next = new Host();
            assertTrue(other.decline(next, later(first), IMAGE));
            expire();
            assertEquals(Optional.of(Fetch.TIMED_OUT), other.failure(later(first), IMAGE));
            release.countDown();
            until(work::isEmpty);
            assertEquals(FAILED, other.inspect(next, first, IMAGE));
            assertTrue(next.fetched.isEmpty());
        } finally {
            other.stop();
        }
    }

    private void expire() throws SQLException {
        execute("UPDATE runworker.publisher_image_pull SET deadline=clock_timestamp() WHERE run_id=?", first.runId());
    }

    @Test
    void anInterruptedFetchCanSaveItsOutcomeBeforeRestoringTheInterrupt() throws Exception {
        assertTrue(pulls.decline(host, first, IMAGE));
        until(() -> !host.fetched.isEmpty());
        pulls.stop();
        until(work::isEmpty);
        assertEquals(Optional.of(Fetch.INTERRUPTED), pulls.failure(first, IMAGE));
    }

    @Test
    void aFailedWriteLogsTheGenerationAndRestoresTheInterruptWithoutLoggingDatabaseText() {
        DataSource unavailable = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class}, (proxy, method, arguments) -> {
                    assertFalse(Thread.currentThread().isInterrupted());
                    throw new SQLException("TEST-secret");
                });
        PublisherPulls stopped = new PublisherPulls(unavailable, work);
        UUID generation = UUID.randomUUID();
        try {
            String log = LoggedText.of(PublisherPulls.class, () -> {
                Thread.currentThread().interrupt();
                stopped.save(generation, Fetch.INTERRUPTED);
                assertTrue(Thread.interrupted());
            });
            assertTrue(log.contains(generation.toString()));
            assertTrue(log.contains(SQLException.class.getName()));
            assertFalse(log.contains("TEST-secret"));
        } finally {
            Thread.interrupted();
            stopped.stop();
        }
    }

    @Test
    void aStoppedExecutorAndAnUnexpectedRegistryErrorHaveOnlyFixedOutcomes() throws Exception {
        host.outcome = null;
        release.countDown();
        assertTrue(pulls.decline(host, first, IMAGE));
        until(() -> pulls.failure(first, IMAGE).isPresent());
        assertEquals(Optional.of(Fetch.PULL_FAILED), pulls.failure(first, IMAGE));
        pulls.stop();
        PublishWorkRun second = permitOf(fixture.waiting());
        assertTrue(pulls.decline(host, second, IMAGE));
        assertEquals(Optional.of(Fetch.INTERRUPTED), pulls.failure(second, IMAGE));
        assertEquals(List.of(IMAGE), host.fetched);
    }

    @Test
    void theAffectedClaimCanStillReadItsFailure() throws Exception {
        release.countDown();
        assertTrue(pulls.decline(host, first, IMAGE));
        until(() -> pulls.failure(first, IMAGE).isPresent());
        PublishWorkRun fresh = later(first);
        assertTrue(publications.claim(fresh));
        assertEquals(Optional.of(Fetch.PULL_FAILED), pulls.failure(fresh, IMAGE));
        assertEquals(Optional.of(Fetch.PULL_FAILED), pulls.failure(fresh, IMAGE));
    }

    @Test
    void aDrainWaitsForTheFetchAndAClosedWorkerStartsNothing() throws Exception {
        assertTrue(pulls.decline(host, first, IMAGE));
        until(() -> !host.fetched.isEmpty());
        work.drain();
        assertFalse(work.whenEmpty(() -> true));
        release.countDown();
        until(work::isEmpty);
        assertTrue(work.whenEmpty(() -> true));
        PublishWorkRun second = permitOf(fixture.waiting());
        assertTrue(pulls.decline(host, second, IMAGE));
        until(() -> pulls.failure(second, IMAGE).isPresent());
        assertEquals(Optional.of(Fetch.INTERRUPTED), pulls.failure(second, IMAGE));
        assertEquals(List.of(IMAGE), host.fetched);
    }

    @Test
    void replacementRetiresTheOldFailureOnlyOnClaim() throws Exception {
        release.countDown();
        assertTrue(pulls.decline(host, first, IMAGE));
        until(() -> pulls.failure(first, IMAGE).isPresent());
        assertFalse(publications.claim(first));
        assertEquals(FAILED, pulls.inspect(host, first, IMAGE));
        PublishWorkRun replacement = permitOf(build);
        assertEquals(DECLINE, pulls.inspect(host, replacement, IMAGE));
        assertTrue(publications.claim(replacement));
        assertTrue(pulls.failure(first, IMAGE).isEmpty());
        assertFalse(pulls.decline(host, later(first), IMAGE));
    }

    @Test
    void restorationAndTerminalCleanupFenceALateFailure() throws Exception {
        ExecuteWorkRun other = fixture.waiting();
        PublishWorkRun second = permitOf(other);
        assertTrue(pulls.decline(host, first, IMAGE));
        assertTrue(pulls.decline(host, second, IMAGE));
        until(() -> !host.fetched.isEmpty());
        host.presence = Presence.PRESENT;
        assertEquals(PRESENT, pulls.inspect(host, first, IMAGE));
        UUID generation = pulls.current(first, IMAGE).orElseThrow().id();
        PublishWorkRun claimed = later(first);
        assertTrue(publications.claim(claimed));
        pulls.restored(claimed, IMAGE, generation);
        runs.terminal(superseded(other));
        release.countDown();
        until(work::isEmpty);
        assertTrue(pulls.failure(first, IMAGE).isEmpty());
        assertTrue(pulls.failure(second, IMAGE).isEmpty());
        assertFalse(pulls.decline(host, later(second), IMAGE));
    }
}
