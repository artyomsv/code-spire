package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.runtime.*;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import javax.sql.DataSource;
import java.sql.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class ParkedOutboxTest extends WorkStoreFixture {
    @Inject RunHost host;
    @Inject DeclinedPermits declined;

    @Test
    void aReturnedPermitLeavesNoReportForTheNextWorkerTest() throws SQLException {
        var command = prepared();
        var ready = ready(command);
        store.buildResult(ready);
        var now = Instant.now();
        var request = permit(command, command.work(), ready.head(), now.minusSeconds(1), now.plusSeconds(60));
        var repair = request.withPermit(request.permit().onExistingBranch("a".repeat(40), null).forReviewFix());
        assertTrue(publications.claim(repair));
        assertTrue(declined.giveBack(repair, null));
        var chosen = UnsentRows.of(List.of(command.runId()));
        assertEquals(1, declined.unreported(chosen).size());

        deleteExactFixtures();

        assertTrue(declined.unreported(chosen).isEmpty());
    }

    @Test void aReturnedLegacyLeaseCanOnlyRenewTheSameRepair() {
        var command = prepared();
        var ready = ready(command);
        store.buildResult(ready);
        var now = Instant.now();
        var request = permit(command, command.work(), ready.head(), now.minusSeconds(3), now.plusSeconds(60));
        var old = request.permit().onExistingBranch("a".repeat(40), "b".repeat(40));
        assertTrue(publications.claim(request.withPermit(old)));
        assertTrue(declined.giveBack(request.withPermit(old), null));
        var renewed = new WorkPublicationPermit(old.work(), old.deliveryAttemptId(), old.head(),
                now.minusSeconds(1), old.expiresAt(), old.protectedPaths(), old.expectedRemoteHead(), old.mergedBaseTip(), true);
        assertFalse(publications.claim(request.withPermit(old.forReviewFix())));
        assertFalse(publications.claim(request.withPermit(renewed.afterParking(UUID.randomUUID()))));
        assertFalse(publications.claim(request.withPermit(renewed.onExistingBranch(old.expectedRemoteHead(), null))));
        assertFalse(publications.claim(request.withPermit(renewed.onExistingBranch("c".repeat(40), old.mergedBaseTip()))));
        assertTrue(publications.claim(request.withPermit(renewed)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aNewPermitMustConsumeTheExactParkedAttemptOnce(boolean cleanedUp) {
        var command = prepared();
        var ready = ready(command);
        String id = command.runId();
        store.recordUnit(id, "TEST-unit");
        store.buildResult(ready);
        Instant now = Instant.now();
        var first = permit(command, command.work(), ready.head(), now.minusSeconds(1), now.plusSeconds(60))
                .permit().onExistingBranch("a".repeat(40), null).forReviewFix();
        var original = new RunCommand.PublishWorkRun(id, first, "TEST-old");
        assertTrue(publications.claim(original));
        var held = store.find(id).orElseThrow();
        assertTrue(store.park(held));
        store.inspect(held, row -> ParkedOutbox.Storage.RETAINED);
        var next = permit(command, command.work(), ready.head(), now.minusSeconds(1), now.plusSeconds(60))
                .permit().onExistingBranch(first.expectedRemoteHead(), null).forReviewFix();
        assertFalse(publications.claim(new RunCommand.PublishWorkRun(id, next.afterParking(UUID.randomUUID()), "TEST")));
        var expired = permit(command, command.work(), ready.head(), now.minusSeconds(60), now.minusSeconds(1))
                .permit().onExistingBranch(first.expectedRemoteHead(), null).forReviewFix().afterParking(first.deliveryAttemptId());
        assertFalse(publications.claim(new RunCommand.PublishWorkRun(id, expired, "TEST")));
        var retry = new RunCommand.PublishWorkRun(id, next.afterParking(first.deliveryAttemptId()), "TEST-new");
        var restarted = new WorkRunStore();
        restarted.dataSource = dataSource;
        restarted.mapper = mapper;
        restarted.encryption = encryption;
        restarted.host = host;
        restarted.leases = leases;
        var afterRestart = new WorkPublicationClaims();
        afterRestart.dataSource = dataSource;
        afterRestart.store = restarted;
        afterRestart.leases = leases;
        afterRestart.users = users;
        afterRestart.host = host;
        assertTrue(afterRestart.claim(retry));
        store.inspect(held, row -> fail("Stale cleanup reached the new writer"));
        assertFalse(publications.expireUnclaimed(new RunCommand.PublishWorkRun(id, expired, "TEST")));
        assertFalse(publications.claim(retry));
        assertFalse(store.park(held));
        assertFalse(store.finish(new RunResult.RunFailed(id, "CANCELLED", "TEST", false, null, List.of()), first.deliveryAttemptId()));
        var current = store.find(id).orElseThrow();
        assertEquals(retry, current.permit());
        assertTrue(declined.giveBack(retry, null));
        if (cleanedUp) {
            var removed = new ArrayList<UUID>();
            declined.clearGivenBack(id, (binding, attempt) -> removed.add(attempt));
            assertEquals(List.of(next.deliveryAttemptId()), removed);
            assertEquals(retry, store.find(id).orElseThrow().permit());
        }
        assertEquals("ready", store.find(id).orElseThrow().state());
        assertFalse(publications.claim(retry));
        var renewed = new WorkPublicationPermit(next.work(), next.deliveryAttemptId(), next.head(),
                now.minusMillis(500), next.expiresAt(), next.protectedPaths())
                .onExistingBranch(first.expectedRemoteHead(), null).forReviewFix();
        assertFalse(publications.claim(retry.withPermit(renewed.afterParking(UUID.randomUUID()))));
        assertTrue(publications.claim(retry.withPermit(renewed.afterParking(first.deliveryAttemptId()))));
        current = store.find(id).orElseThrow();
        assertTrue(store.park(current));
        store.inspect(current, row -> ParkedOutbox.Storage.RETAINED);
        assertFalse(publications.claim(original));
        assertFalse(publications.claim(retry));
        assertEquals(ready, store.find(id).orElseThrow().ready());
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancel", "revoke"})
    void aSpentPermitAndItsOutboxSurviveBothCrashWindows(String stop) {
        var command = prepared();
        String id = command.runId();
        var ready = ready(command);
        store.recordUnit(id, "TEST-unit");
        store.buildResult(ready);
        store.acknowledged(ready);
        var original = permit(command, command.work(), ready.head(), Instant.now().minusSeconds(1), Instant.now().plusSeconds(60));
        var permit = original.permit().onExistingBranch("a".repeat(40), "c".repeat(40)).forReviewFix();
        var request = new RunCommand.PublishWorkRun(id, permit, original.scmCredential());
        assertTrue(publications.claim(request));
        var publishing = store.find(id).orElseThrow();
        store.cancelReady(new RunResult.RunFailed(id, "CANCELLED", "TEST-stale", false, ready.tokenUsage(), List.of()));
        assertEquals("publishing", store.find(id).orElseThrow().state());
        assertTrue(store.park(publishing));
        assertFalse(store.park(publishing));

        var restarted = new WorkRunStore();
        restarted.dataSource = dataSource;
        restarted.mapper = mapper;
        restarted.encryption = encryption;
        restarted.host = host;
        restarted.leases = leases;
        var parked = restarted.find(id).orElseThrow();
        assertEquals("parked", parked.state());
        assertEquals(ready, parked.ready());
        assertEquals(request, parked.permit());
        assertEquals("TEST-unit", parked.unitId());
        assertEquals(unit(id), parked.unit());
        assertEquals(command, parked.execution());
        assertFalse(parked.parkedChecked());
        assertTrue(pending(id).isEmpty(), "storage must be checked before advertising availability");
        assertFalse(publications.claim(request));
        assertFalse(restarted.claimPublicationRecovery(id, Instant.now().plusSeconds(60)));
        assertFalse(releases.stillDue(id));
        assertFalse(restarted.awaitingRelease().contains(parked));
        var cancelled = new RunResult.RunFailed(id, "CANCELLED", "TEST-stop", false, ready.tokenUsage(), List.of());
        restarted.terminal(cancelled);
        assertNull(store.find(id).orElseThrow().terminal());

        restarted.inspect(parked, row -> ParkedOutbox.Storage.RETAINED);
        var notice = new dev.codespire.contract.event.RunPublicationParked(id, command.work(), permit.deliveryAttemptId(),
                ready.head(), permit.expectedRemoteHead(), true);
        assertEquals(List.of(notice), pending(id));
        assertTrue(restarted.pendingParked().contains(notice), "a crash after send repeats the same notification");
        restarted.acknowledged(notice);
        assertTrue(pending(id).isEmpty());
        assertEquals("parked", store.find(id).orElseThrow().state());
        restarted.inspect(parked, row -> ParkedOutbox.Storage.LOST);
        store.acknowledged(notice);
        store.inspect(parked, row -> ParkedOutbox.Storage.RETAINED);
        assertFalse(assertInstanceOf(dev.codespire.contract.event.RunPublicationParked.class, pending(id).getFirst()).available());
        store.update("UPDATE runworker.work_run SET published_on='TEST-other' WHERE run_id=?", id);
        restarted.inspect(parked, row -> fail("Only the publishing host can inspect storage"));
        assertTrue(restarted.parkedDue().stream().noneMatch(row -> id.equals(row.execution().runId())));
        if ("cancel".equals(stop)) assertTrue(claims.claim(id, RunDispatcher.CANCEL_SLOT));
        else store.revoke(new RunCommand.HoldWorkRun(id, command.work()));
        assertTrue(restarted.parkedDue().stream().anyMatch(row -> id.equals(row.execution().runId())));
        restarted.dropParked(parked, cancelled);
        assertEquals(List.of(cancelled), pending(id));
        assertTrue(store.awaitingRelease().stream().anyMatch(row -> id.equals(row.execution().runId())));
        assertFalse(publications.claim(request));
    }


    @Test void parkedNoticesCannotFillTheReadyPage() {
        for (int index = 0; index < 20; index++) {
            var command = prepared();
            var ready = ready(command);
            store.recordUnit(command.runId(), "TEST-unit-" + index);
            store.buildResult(ready);
            store.acknowledged(ready);
            var permit = permit(command, command.work(), ready.head(), Instant.now().minusSeconds(1), Instant.now().plusSeconds(60))
                    .permit().onExistingBranch("a".repeat(40), null).forReviewFix();
            assertTrue(publications.claim(new RunCommand.PublishWorkRun(command.runId(), permit, "TEST")));
            var held = store.find(command.runId()).orElseThrow();
            assertTrue(store.park(held));
            store.inspect(held, row -> ParkedOutbox.Storage.RETAINED);
        }
        var ready = ready(prepared());
        store.buildResult(ready);
        assertEquals(20, store.pendingParked().size());
        assertTrue(store.pendingResults().contains(ready));
    }

    @Test void aParkedPageRotatesEvenWhenNoRowsFinish() {
        for (int i = 0; i < 21; i++) {
            var command = prepared();
            var ready = ready(command);
            store.buildResult(ready);
            var permit = permit(command, command.work(), ready.head(), Instant.now().minusSeconds(1), Instant.now().plusSeconds(60))
                    .permit().onExistingBranch("a".repeat(40), null).forReviewFix();
            assertTrue(publications.claim(new RunCommand.PublishWorkRun(command.runId(), permit, "TEST")));
            assertTrue(store.park(store.find(command.runId()).orElseThrow()));
        }
        var visited = new HashSet<String>();
        for (int i = 0; i < 2; i++)
            store.parkedDue().forEach(row -> visited.add(row.execution().runId()));
        assertTrue(visited.containsAll(ids));
    }

    @Test
    void aRenewalCanExpireAfterTheReturnedPublisherWasRemoved() {
        var command = prepared();
        var ready = ready(command);
        store.buildResult(ready);
        var now = Instant.now();
        var first = permit(command, command.work(), ready.head(), now.minusSeconds(60), now.plusSeconds(60));
        var repair = first.withPermit(first.permit().onExistingBranch("a".repeat(40), null).forReviewFix());
        assertTrue(publications.claim(repair));
        assertTrue(declined.giveBack(repair, null));
        declined.clearGivenBack(command.runId(), (binding, attempt) -> assertEquals(repair.permit().deliveryAttemptId(), attempt));

        var permit = repair.permit();
        var expired = new WorkPublicationPermit(permit.work(), permit.deliveryAttemptId(), permit.head(),
                now.minusSeconds(30), now.minusSeconds(1), permit.protectedPaths())
                .onExistingBranch(permit.expectedRemoteHead(), null).forReviewFix();
        assertFalse(publications.expireUnclaimed(repair.withPermit(expired.onExistingBranch("c".repeat(40), null))));
        assertTrue(publications.expireUnclaimed(repair.withPermit(expired)));
        assertFalse(publications.expireUnclaimed(repair.withPermit(expired)));
        var result = assertInstanceOf(RunResult.RunFailed.class, store.find(command.runId()).orElseThrow().terminal());
        assertEquals(permit.deliveryAttemptId(), result.unpublishedAttemptId());
    }

    @Test void expiryConsumesOnlyAnUnclaimedReviewAttempt() {
        var command = prepared();
        var ready = ready(command);
        store.buildResult(ready);
        var expired = permit(command, command.work(), ready.head(), Instant.now().minusSeconds(60), Instant.now().minusSeconds(1))
                .permit().onExistingBranch("a".repeat(40), null).forReviewFix();
        var request = new RunCommand.PublishWorkRun(command.runId(), expired, "TEST");
        assertTrue(publications.expireUnclaimed(request));
        assertFalse(publications.expireUnclaimed(request));
        var result = assertInstanceOf(RunResult.RunFailed.class, store.find(command.runId()).orElseThrow().terminal());
        assertEquals(expired.deliveryAttemptId(), result.unpublishedAttemptId());
        assertEquals(ready.tokenUsage(), result.tokenUsage());
    }
}
