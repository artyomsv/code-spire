package dev.codespire.runworker;

import static dev.codespire.contract.event.RunWorkStoreUnavailable.PUBLISHER_IMAGE_PULL;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand.PublishWorkRun;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldObjectName;
import dev.codespire.runtime.PublisherImages.Fetch;
import dev.codespire.runtime.PublisherImages.Presence;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The first confirmed, unstarted claim decides a saved fetch failure. */
@QuarkusTest
class FailedPublisherPullTest extends StoredPublisherImageCase {
    private void denied() throws Exception {
        outcome = Fetch.PULL_FAILED;
        returned(first);
        release.countDown();
        until(() -> worker.pulls.failure(first, "TEST-image").isPresent());
        assertWaiting();
    }

    private void assertWaiting() {
        assertEquals("ready", rowOf(build).state());
        assertEquals(HeldBuildFixture.ready(build), rowOf(build).ready());
        assertNull(rowOf(build).terminal());
        assertEquals(Fetch.PULL_FAILED, worker.pulls.failure(first, "TEST-image").orElseThrow());
        assertEquals(0, publisherCalls);
        assertEquals(1, fetched.size());
    }

    private RunResult.RunFailed assertFailed(PublishWorkRun claimed, Fetch reason) {
        assertEquals(claimed, rowOf(build).permit());
        RunResult.RunFailed failed = failureOf(build);
        assertEquals("PUBLISHER_FAILED", failed.cause());
        assertEquals("The publication host could not pull the publisher image (" + reason
                + "). Check image availability and registry access on the publication host.", failed.detail());
        assertEquals(Boolean.FALSE, failed.facts().pushed());
        assertEquals(payer, failed.payer());
        assertEquals(rowOf(build).ready().tokenUsage(), failed.tokenUsage());
        assertTrue(worker.pulls.failure(first, "TEST-image").isEmpty());
        assertEquals(0, publisherCalls);
        assertEquals(1, fetched.size());
        return failed;
    }

    @Test
    void aDeclineThatWinsDuringInspectionLeavesTheFailureForTheNextClaim() throws Exception {
        denied();
        PublishWorkRun refused = later(first);
        inspecting = () -> assertTrue(declined.decline(refused, PUBLISHER_IMAGE_PULL));
        worker.publish(refused);
        assertTrue(declined.isDeclined(refused));
        assertWaiting();
        inspecting = () -> { };
        PublishWorkRun next = later(refused);
        worker.publish(next);
        assertEquals(assertFailed(next, Fetch.PULL_FAILED), fixture.reported.getLast());
    }

    @Test
    void aLosingHostWithTheImageCannotEraseTheClaimantsFailure() throws Exception {
        denied();
        PublishWorkRun refused = later(first);
        host.presence = Presence.PRESENT;
        inspecting = () -> assertTrue(declined.decline(refused, PUBLISHER_IMAGE_PULL));
        worker.publish(refused);
        assertWaiting();
        inspecting = () -> { };
        host.presence = Presence.ABSENT;
        PublishWorkRun next = later(refused);
        worker.publish(next);
        assertFailed(next, Fetch.PULL_FAILED);
    }

    private enum ClaimFault { BEFORE_COMMIT, LOST_REPLY }

    /** The automatic retry is refused after the first fault. */
    private void loseClaimAnswer(ClaimFault fault) {
        worker.publications = new WorkPublicationClaims() {
            private int tries;

            @Override HeldClaim attempt(PublishWorkRun request, WaitLimit wait) {
                if (++tries > 1) return HeldClaim.REFUSED;
                if (fault == ClaimFault.BEFORE_COMMIT) throw new IllegalStateException("TEST database unavailable");
                assertTrue(publications.attempt(request, wait).isClaimed());
                throw new Unanswered(new SQLException("TEST lost commit reply"));
            }
        };
        worker.publications.dataSource = dataSource;
    }

    @Test
    void anExceptionBeforeCommitLeavesTheFailureForAFreshClaim() throws Exception {
        denied();
        loseClaimAnswer(ClaimFault.BEFORE_COMMIT);
        PublishWorkRun refused = later(first);
        worker.publish(refused);
        assertWaiting();
        worker.publications = publications;
        PublishWorkRun next = later(refused);
        worker.publish(next);
        assertFailed(next, Fetch.PULL_FAILED);
    }

    @Test
    void onlyRecoveryOfTheCommittedClaimCanReportAfterALostReply() throws Exception {
        denied();
        loseClaimAnswer(ClaimFault.LOST_REPLY);
        PublishWorkRun claimed = later(first);
        worker.publish(claimed);
        assertEquals("publishing", rowOf(build).state());
        assertNull(rowOf(build).terminal());
        assertTrue(worker.pulls.failure(claimed, "TEST-image").isPresent());
        worker.publications = publications;
        worker.recover();
        assertEquals(assertFailed(claimed, Fetch.PULL_FAILED), fixture.reported.getLast());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anInspectionFaultReleasesSecretsOnlyWhenThePermitGoesBack(boolean started) throws Exception {
        denied();
        PublishWorkRun next = later(first);
        inspecting = () -> {
            if (inspected.size() == 3) {
                if (started) assertTrue(places.starts(next, () -> true));
                host.presence = Presence.INSPECTION_FAILED;
            }
        };
        worker.publish(next);
        assertEquals(!started, declined.isDeclined(next));
        assertEquals(started, LiveSecrets.holds(build.runId() + WorkRunWorker.PUBLICATION_SECRETS));
        assertEquals(started ? "publishing" : "ready", rowOf(build).state());
        assertEquals(0, publisherCalls);
    }

    @Test
    void aConcurrentStartFencesTheFailureAndRecoveryCannotRuleOutAPush() throws Exception {
        denied();
        PublishWorkRun claimed = later(first);
        inspecting = () -> {
            if (inspected.size() == 3) {
                places.once(build.runId(), () -> PublicationPlaces.Place.STORE);
                assertTrue(places.starts(claimed, () -> true));
            }
        };
        worker.publish(claimed);
        assertEquals("publishing", rowOf(build).state());
        worker.recover();
        assertTrue(failureOf(build).detail().contains("PUBLICATION_UNKNOWN"));
        assertNull(failureOf(build).facts().pushed());
        assertEquals(0, publisherCalls);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theOldClaimCannotActOnANewerIssuanceOfTheSameAttempt(boolean restored) throws Exception {
        denied();
        PublishWorkRun old = later(first);
        PublishWorkRun replacement = later(old);
        inspecting = () -> {
            if (inspected.size() == 3) {
                if (restored) host.presence = Presence.PRESENT;
                assertTrue(declined.giveBackUnstarted(old));
                assertTrue(publications.claim(replacement));
            }
        };
        worker.publish(old);
        assertEquals(replacement, rowOf(build).permit());
        assertEquals("publishing", rowOf(build).state());
        assertNull(rowOf(build).terminal());
        assertEquals(0, publisherCalls);
    }

    @Test
    void aFetchThatCompletesDuringRestorationLeavesTheCurrentClaimValid() throws Exception {
        returned(first);
        until(() -> !fetched.isEmpty());
        var generation = worker.pulls.current(first, "TEST-image").orElseThrow();
        host.presence = Presence.PRESENT;
        inspecting = () -> {
            if (inspected.size() == 3) {
                new PublisherPullRows(dataSource).complete(generation.id(), Fetch.READY);
            }
        };
        worker.publish(later(first));
        assertEquals(3, inspected.size());
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertEquals(List.of(true), host.marks);
    }

    @Test
    void losingTheLeaseBetweenChecksPreventsTerminalReporting() throws Exception {
        denied();
        inspecting = () -> {
            if (inspected.size() == 3) leases.release(build.runId());
        };
        worker.publish(later(first));
        assertEquals("publishing", rowOf(build).state());
        assertNull(rowOf(build).terminal());
        assertTrue(worker.pulls.failure(first, "TEST-image").isPresent());
        assertEquals(0, publisherCalls);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void restorationBeforeOrAfterClaimOverridesTheFailure(int restoredAt) throws Exception {
        denied();
        inspecting = () -> {
            if (inspected.size() == restoredAt) host.presence = Presence.PRESENT;
        };
        worker.publish(later(first));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertEquals(List.of(true), host.marks);
        assertEquals(1, fetched.size());
    }

    @Test
    void aClaimantClearsTheFailureOnlyAfterConfirmingRestoration() throws Exception {
        denied();
        host.presence = Presence.PRESENT;
        pruned = true;
        PublishWorkRun next = later(first);
        worker.publish(next);
        assertEquals(3, inspected.size());
        assertTrue(declined.isDeclined(next));
        assertTrue(worker.pulls.current(first, "TEST-image").isEmpty());
    }

    @Test
    void aReplacementAttemptGetsItsOwnPull() throws Exception {
        denied();
        until(background::isEmpty);
        outcome = Fetch.READY;
        PublishWorkRun other = permitOf(build);
        returned(other);
        until(() -> host.presence == Presence.PRESENT);
        worker.publish(later(other));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertEquals(2, fetched.size());
        assertEquals(List.of(true), host.marks);
    }

    @Test
    void tenMinuteTimeoutEndsOnceDespiteRecurringPermits() throws Exception {
        outcome = Fetch.TIMED_OUT;
        returned(first);
        until(() -> !fetched.isEmpty());
        PublishWorkRun current = first;
        for (int minute = 1; minute < 10; minute++) {
            current = nextMinute(current);
            returned(current);
        }
        PublishWorkRun last = nextMinute(current);
        release.countDown();
        until(background::isEmpty);
        worker.publish(last);
        worker.publish(last);
        worker.publish(later(last));
        RunResult.RunFailed failed = assertFailed(last, Fetch.TIMED_OUT);
        assertEquals(List.of(failed), fixture.reported.stream().filter(RunResult.RunFailed.class::isInstance).toList());
    }

    @Test
    void denialIsSanitizedAndTheStoredResultIsRetriedUntilAcknowledged() throws Exception {
        String fetchLog = LoggedText.of(PublisherPulls.class, () ->
                assertDoesNotThrow(this::denied));
        worker.results = new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                fixture.reported.add(result);
                return false;
            }
        };
        PublishWorkRun claimed = later(first);
        String publicationLog = LoggedText.of(WorkRunWorker.class, () -> worker.publish(claimed));
        RunResult.RunFailed failed = assertFailed(claimed, Fetch.PULL_FAILED);
        assertEquals(failed, fixture.reported.getLast());
        assertEquals(List.of(failed), runs.pendingResults(UnsentRows.of(List.of(build.runId()))));
        HeldBuildFixture restarted = new HeldBuildFixture(runs, verifies, host);
        restarted.builds.declined = declined;
        restarted.builds.answers.sendOf(build.runId());
        restarted.builds.answers.sendOf(build.runId());
        assertEquals(List.of(failed), restarted.reported);
        worker.publish(claimed);
        worker.publish(later(claimed));
        assertEquals(2, fixture.reported.size());
        assertFailed(claimed, Fetch.PULL_FAILED);
        String visible = fetchLog + publicationLog + fixture.reported + restarted.reported;
        for (String secret : List.of("TEST-raw-denial", "TEST-user", "TEST-registry-secret", "TEST-scm-ciphertext",
                "TEST-harness-ciphertext", "TEST-held-secret-0123456789")) {
            assertFalse(visible.contains(secret));
        }
    }

    @Test
    void failureKeepsTheObjectUntilRetentionReleasesTheBuild() throws Exception {
        denied();
        PublishWorkRun next = later(first);
        worker.publish(next);
        assertFailed(next, Fetch.PULL_FAILED);
        assertTrue(releases.stillDue(build.runId()));
        assertTrue(runs.awaitingRelease().stream().noneMatch(row -> row.execution().runId().equals(build.runId())));
        HeldRetention retention = retentionForOneWeek();
        host.isHeld = false;
        List<String> deleted = new CopyOnWriteArrayList<>();
        HeldObjectSweep sweep = new HeldObjectSweep();
        sweep.objects = objects;
        sweep.calls = new BuildStoreCalls() {
            @Override void delete(UUID store, String name) {
                assertEquals(storeId, store);
                deleted.add(name);
            }
        };
        retention.sweep();
        sweep.sweep();
        assertTrue(deleted.isEmpty());
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '8 days' WHERE run_id=?", build.runId());
        retention.sweep();
        assertFalse(releases.stillDue(build.runId()));
        sweep.sweep();
        sweep.sweep();
        assertEquals(List.of(HeldObjectName.of(build.runId())), deleted);
    }

    private HeldRetention retentionForOneWeek() {
        HeldRetention retention = new HeldRetention();
        retention.store = runs;
        retention.releases = releases;
        retention.hosts = hosts;
        retention.runtime = host;
        retention.leases = leases;
        retention.retention = Duration.ofDays(7);
        return retention;
    }
}
