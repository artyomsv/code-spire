package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.runtime.RuntimeType;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** A held build in a build store, on the real tables: no copy of the store's keys, no permit twice, no disk in use removed. */
@QuarkusTest
class HeldBuildStoreTest extends HeldBuildCase {
    private static final SealedBuildStore STORE =
            new SealedBuildStore(UUID.fromString("00000000-0000-0000-0000-000000000674"), 1, "TEST-sealed-connection");
    private static final SealedBuildStore EARLIER =
            new SealedBuildStore(UUID.fromString("00000000-0000-0000-0000-000000000675"), 1, "TEST-sealed-connection");

    @Inject
    HeldDisks disks;

    @Inject
    EncryptionService encryption;

    /** A deleted store must leave no copy of its keys, not in an encrypted command either. */
    @Test
    void theRowOfABuildKeepsNoConnection() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun build = fixture.retryOf(held);

        assertTrue(runs.claim(build.withStore(STORE).withStartStore(EARLIER)).isClaimed());

        assertEquals(build, rowOf(build).execution());
    }

    @Test
    void theRowOfACheckKeepsNoConnection() throws SQLException {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        assertTrue(verifies.claim(check.withStore(STORE)).isClaimed());
        assertEquals(List.of(check), verifies.endable(RuntimeType.DOCKER, Set.of()).stream().filter(row -> row.runId().equals(check.runId())).toList());

        RunCommand.ExecuteWorkRun taken = fixture.waiting();
        runs.claim(fixture.retryOf(taken));
        RunCommand.VerifyWork refused = HeldBuildFixture.checkOf(taken);
        assertEquals(HeldClaim.Answer.REFUSED, verifies.claim(refused.withStore(STORE)).answer());
        assertFalse(commandOf(refused).contains(STORE.connection()));
    }

    @Test
    void theStoredCommandHasNoRegistry() throws SQLException {
        SealedImageRegistry registry = new SealedImageRegistry(UUID.randomUUID(), 1, "TEST-registry-ciphertext");
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting()).withImages(List.of(CheckImagesCase.JDK));
        assertTrue(verifies.claim(check.withRegistry(registry)).isClaimed());
        assertFalse(commandOf(check).contains(registry.connection()));
        assertTrue(commandOf(check).contains("jdk21"), "the images are no secret");

        RunCommand.ExecuteWorkRun taken = fixture.waiting();
        runs.claim(fixture.retryOf(taken));
        RunCommand.VerifyWork refused = HeldBuildFixture.checkOf(taken);
        assertEquals(HeldClaim.Answer.REFUSED, verifies.claim(refused.withRegistry(registry)).answer());
        assertFalse(commandOf(refused).contains(registry.connection()));
    }

    private String commandOf(RunCommand.VerifyWork check) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT command FROM runworker.work_verify WHERE attempt_id=?")) {
            ps.setObject(1, check.attemptId());
            try (ResultSet row = ps.executeQuery()) {
                assertTrue(row.next());
                return new String(encryption.decrypt(row.getBytes(1), "work-verify:" + check.attemptId() + ":command"),
                        StandardCharsets.UTF_8);
            }
        }
    }

    @Test
    void theRowOfAPublicationKeepsNoConnection() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();

        assertTrue(publications.claim(HeldBuildFixture.permitOf(held).withStore(STORE)));

        assertNull(rowOf(held).permit().store());
    }

    @Test
    void aPermitThatWasNotTakenIsRefusedAndTheNextOneIsNot() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.PublishWorkRun permit = permitOf(held);
        assertFalse(declined.isDeclined(permit));

        assertTrue(declined.decline(permit));

        assertTrue(declined.isDeclined(permit));
        assertFalse(publications.claim(permit));
        assertEquals("ready", rowOf(held).state());
        assertFalse(declined.isDeclined(later(permit)));
        assertTrue(publications.claim(later(permit)));
    }

    @Test
    void expiryOfAReturnedReviewPermitCannotDiscardTheWaitingBuild() {
        var held = fixture.waiting();
        var first = permitOf(held);
        var permit = first.permit().onExistingBranch("a".repeat(40), null).forReviewFix();
        assertTrue(declined.decline(first.withPermit(permit)));
        // Model expiry with the same (attempt, issue time) that the worker returned.
        var expired = new WorkPublicationPermit(permit.work(), permit.deliveryAttemptId(), permit.head(),
                permit.issuedAt(), permit.issuedAt().plusNanos(1000), permit.protectedPaths())
                .onExistingBranch(permit.expectedRemoteHead(), null).forReviewFix();
        assertFalse(publications.expireUnclaimed(first.withPermit(expired)));
        assertEquals("ready", rowOf(held).state());
        assertTrue(publications.claim(later(first).withPermit(later(first).permit()
                .onExistingBranch(permit.expectedRemoteHead(), null).forReviewFix())));
    }

    /** Another worker's copy of the same permit was faster: the build is being published, and nothing may take that back. */
    @Test
    void aPermitThatWasClaimedCannotBeDeclined() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.PublishWorkRun permit = permitOf(held);
        assertTrue(publications.claim(permit));

        assertFalse(declined.decline(permit));

        assertEquals(List.of(), reportsOf(held));
    }

    /** The claim of the same permit holds this lock, so only one of the two happens. */
    @Test
    void aRefusalWaitsForWhoeverUsesTheBuild() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        Future<Boolean> refusal;
        try (LockHolder claim = new LockHolder(held)) {
            refusal = threads.submit(() -> declined.decline(permitOf(held)));
            until(() -> claim.waiting() == 1);
        }
        assertTrue(refusal.get(30, TimeUnit.SECONDS));
    }

    @Test
    void aReportIsOwedUntilTheBrokerHasIt() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.PublishWorkRun permit = permitOf(held);
        declined.decline(permit);
        declined.decline(permit);

        assertEquals(List.of(new RunWorkStoreUnavailable(held.runId(), permit.permit().deliveryAttemptId(),
                permit.permit().issuedAt())), reportsOf(held));
        declined.reported(reportsOf(held).getFirst());

        assertEquals(List.of(), reportsOf(held));
        assertTrue(declined.isDeclined(permit), "it is still refused");
    }

    /** A report that the broker did not take is made again from the row. */
    @Test
    void aReportThatIsSentAgainKeepsItsCause() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        declined.decline(permitOf(held), RunWorkStoreUnavailable.PUBLISHER_NOT_READY);

        assertEquals(List.of(RunWorkStoreUnavailable.PUBLISHER_NOT_READY),
                reportsOf(held).stream().map(RunWorkStoreUnavailable::cause).toList());
    }

    private List<RunWorkStoreUnavailable> reportsOf(RunCommand.ExecuteWorkRun held) {
        return declined.unreported().stream().filter(report -> report.runId().equals(held.runId())).toList();
    }

    @Test
    void anOldPermitIsForgotten() throws SQLException {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.PublishWorkRun old = permitOf(held);
        declined.decline(old);
        execute("UPDATE runworker.work_publication_declined SET expires_at=now()-interval '2 days' WHERE run_id=?", held.runId());

        declined.decline(later(old));

        assertFalse(declined.isDeclined(old));
        assertTrue(declined.isDeclined(later(old)));
    }

    private RunCommand.ExecuteWorkRun inStore() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        execute("UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-object',data_key='TEST'::bytea,"
                + "stored_at=now(),stored_bytes=1,ready_sent_at=now() WHERE run_id=?", build.runId());
        return build;
    }

    private boolean isRemoved(RunCommand.ExecuteWorkRun build) {
        AtomicBoolean isCalled = new AtomicBoolean();
        boolean isDropped = disks.drop(build.runId(), () -> {
            isCalled.set(true);
            return true;
        });
        assertEquals(isDropped, isCalled.get(), "the arm is asked only when nobody uses the build");
        return isDropped;
    }

    @Test
    void theDiskOfABuildThatIsCheckedStays() throws SQLException {
        RunCommand.ExecuteWorkRun build = inStore();
        verifies.claim(HeldBuildFixture.checkOf(build));

        assertFalse(isRemoved(build));
    }

    @Test
    void theDiskThatANextBuildReadsStays() throws SQLException {
        RunCommand.ExecuteWorkRun build = inStore();
        runs.claim(fixture.retryOf(build));

        assertFalse(isRemoved(build));
    }

    @Test
    void theDiskThatAPublicationReadsStays() throws SQLException {
        RunCommand.ExecuteWorkRun build = inStore();
        assertTrue(publications.claim(HeldBuildFixture.permitOf(build)));

        assertFalse(isRemoved(build));
    }

    @Test
    void theDiskOfABuildThatWaitsIsRemovedOnce() throws SQLException {
        RunCommand.ExecuteWorkRun build = inStore();

        assertTrue(isRemoved(build));
        assertFalse(disks.owed().contains(build.runId()));
    }

    /** The removal may take minutes, and nothing about the build may wait for it. A later pass sends the ready. */
    @Test
    void theDiskOfABuildWhoseReadyWasNotSentStays() throws SQLException {
        RunCommand.ExecuteWorkRun build = inStore();
        execute("UPDATE runworker.work_run SET ready_sent_at=NULL WHERE run_id=?", build.runId());

        assertFalse(isRemoved(build));
        assertFalse(disks.owed().contains(build.runId()));

        runs.acknowledged(HeldBuildFixture.ready(build));
        assertTrue(isRemoved(build));
    }

    /** A user that starts while the disk goes waits for the lock, and then finds the build in the store only. */
    @Test
    void aPermitWaitsWhileTheDiskIsRemoved() throws Exception {
        RunCommand.ExecuteWorkRun build = inStore();
        Future<HeldClaim> publishing;
        try (LockHolder removal = new LockHolder(build)) {
            assertFalse(isRemoved(build), "somebody has the build, so this pass leaves it");
            publishing = threads.submit(() -> publications.attempt(HeldBuildFixture.permitOf(build),
                    WaitLimit.of(Duration.ofSeconds(30))));
            until(() -> removal.waiting() == 1);
        }
        assertTrue(publishing.get(30, TimeUnit.SECONDS).isClaimed());
    }
}
