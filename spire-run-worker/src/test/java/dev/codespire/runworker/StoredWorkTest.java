package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.runtime.RuntimeCallFailedException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the worker decides about a build in a build store, with the fakes of {@link WorkRunWorkerTest}. */
class StoredWorkTest {
    private final WorkRunWorkerTest base = new WorkRunWorkerTest();
    private final String run = base.command.runId();

    @BeforeEach
    void wire() {
        base.noHeldSecrets();
        base.wire();
    }

    @AfterEach
    void close() {
        base.close();
    }

    /** The orchestrator takes a declined permit back and sends the next one, which was issued later. */
    private RunCommand.PublishWorkRun nextPermit() {
        WorkPublicationPermit first = base.permit.permit();
        return base.permit.withPermit(new WorkPublicationPermit(first.work(), first.deliveryAttemptId(), first.head(),
                first.issuedAt().plusSeconds(1), first.expiresAt(), first.protectedPaths()));
    }

    private void execute(RunCommand.ExecuteWorkRun command) {
        base.worker.execute(Message.of((RunCommand) command, () -> CompletableFuture.completedFuture(null)), command)
                .toCompletableFuture().join();
    }

    private RunCommand.ExecuteWorkRun retry() {
        return new RunCommand.ExecuteWorkRun(base.command.execution().fromCheckpoint("TEST-previous", base.ready.head()),
                base.command.work());
    }

    /** A store without an answer is no reason to lose a build: nothing is claimed, cancelled or published. */
    @Test
    void aStoreWithoutAnAnswerAtTheDeliveryClaimsNothingAndSaysSo() {
        base.builds.answer = StoreAnswer.NO_ANSWER;

        base.worker.publish(base.permit);

        assertEquals(0, base.publicationClaims);
        assertEquals(0, base.publications);
        assertEquals("ready", base.state);
        assertNull(base.terminal);
        assertEquals(List.of(FakeDeclinedPermits.reportOf(base.permit)), base.reported);
    }

    /** Such an arm publishes from the disk and from nowhere else, so its deliveries work as they did before the stores. */
    @Test
    void anArmThatKeepsItsDisksIsNeverHeldBackByASilentStore() {
        base.builds.answer = StoreAnswer.NO_ANSWER;
        base.runtime.canDrop = false;
        base.runtime.diskUnread = new RuntimeCallFailedException("TEST the arm gives no answer");

        base.worker.publish(base.permit);

        assertEquals(1, base.publications);
        assertEquals(0, base.builds.asked);
        assertFalse(base.reported.contains(FakeDeclinedPermits.reportOf(base.permit)));
    }

    /** A store that is down holds up no build that is still on its disk. */
    @Test
    void aBuildThatIsStillOnTheDiskIsPublishedWithoutAskingTheStore() {
        base.builds.answer = StoreAnswer.NO_ANSWER;
        base.runtime.onDisk = true;

        base.worker.publish(base.permit);

        assertEquals(1, base.publications);
        assertEquals(0, base.builds.asked);
    }

    @Test
    void theNextPermitPublishesAndMayBringNewerKeys() {
        base.builds.answer = StoreAnswer.NO_ANSWER;
        base.worker.publish(base.permit);
        base.builds.answer = StoreAnswer.THERE;
        SealedBuildStore store = new SealedBuildStore(FakeStoredBuilds.STORE, 2, "TEST-newer-ciphertext");

        base.worker.publish(nextPermit().withStore(store));

        assertEquals(1, base.publications);
        assertEquals(List.of(store), base.builds.learned);
    }

    /** The broker may give the same record twice, and the orchestrator takes this permit back. */
    @Test
    void aPermitThatWasNotTakenIsNeverTakenLater() {
        base.builds.answer = StoreAnswer.NO_ANSWER;
        base.worker.publish(base.permit);
        base.builds.answer = StoreAnswer.THERE;

        base.worker.publish(base.permit);

        assertEquals(0, base.publicationClaims);
        assertEquals(1, base.reported.size(), "the broker had the report, so it is not sent again");
    }

    /** Without this report the permit expires and the item ends. */
    @Test
    void aReportThatTheBrokerRefusedIsSentUntilItIsTaken() {
        base.builds.answer = StoreAnswer.NO_ANSWER;
        base.reportAccepted = false;
        base.worker.publish(base.permit);
        base.worker.flushResults();
        assertEquals(1, base.declined.unreported().size());

        base.reportAccepted = true;
        base.worker.flushResults();

        assertEquals(List.of(), base.declined.unreported());
        assertEquals(FakeDeclinedPermits.reportOf(base.permit), base.reported.getLast());
    }

    /** Only the publisher can say that the object is lost, and it says so as CHECKPOINT_MISSING. */
    @Test
    void aMissingObjectIsLeftToThePublisher() {
        base.builds.answer = StoreAnswer.MISSING;

        base.worker.publish(base.permit);

        assertEquals(1, base.publications);
    }

    /** A repeated permit of a build that is being published must not make the orchestrator send another one. */
    @Test
    void aBuildThatIsBeingPublishedIsNotAskedFor() {
        base.builds.answer = StoreAnswer.NO_ANSWER;
        base.state = "publishing";
        base.permitAllowed = false;

        base.worker.publish(base.permit);

        assertEquals(0, base.builds.asked);
        assertEquals(1, base.publicationClaims);
        assertTrue(base.reported.isEmpty());
    }

    @Test
    void aReadyNamesTheStoreOnlyWhenTheStoreConfirmedIt() {
        base.execute();
        assertNull(assertInstanceOf(RunResult.RunWorkReady.class, base.reported.getLast()).heldIn());

        base.builds.isConfirmed = true;
        base.execute();

        assertEquals(HeldIn.store(FakeStoredBuilds.STORE),
                assertInstanceOf(RunResult.RunWorkReady.class, base.reported.getLast()).heldIn());
    }

    @Test
    void recoveryFreesTheDiskOfABuildThatTheStoreHas() {
        base.builds.owedDrops = List.of(run);
        base.builds.answer = StoreAnswer.THERE;

        base.worker.recover();

        assertTrue(base.events.contains("drop"));
        assertEquals(List.of(run), base.builds.dropped);
    }

    /** The disk is the last other copy, so a store that lost the object, or says nothing, must not cost it. */
    @Test
    void theDiskStaysUnlessTheStoreSaysNowThatItHasTheBuild() {
        base.builds.owedDrops = List.of(run);
        for (StoreAnswer answer : List.of(StoreAnswer.MISSING, StoreAnswer.NO_ANSWER)) {
            base.builds.answer = answer;

            base.worker.recover();

            assertFalse(base.events.contains("drop"), answer.name());
        }
    }

    @Test
    void aDiskThatCannotBeReadLeavesTheAnswerToTheStore() {
        base.builds.answer = StoreAnswer.NO_ANSWER;
        base.runtime.diskUnread = new RuntimeCallFailedException("TEST the arm gives no answer");

        base.worker.publish(base.permit);

        assertEquals(0, base.publications);
        assertEquals(1, base.builds.asked);
    }

    /** Each pass comes after five seconds, and an arm that removes nothing has nothing to ask for. */
    @Test
    void anArmThatRemovesNoDiskAsksNoStore() {
        base.builds.owedDrops = List.of(run);
        base.builds.answer = StoreAnswer.THERE;
        base.runtime.canDrop = false;

        base.worker.recover();

        assertEquals(0, base.builds.asked);
        assertFalse(base.events.contains("drop"));
    }

    @Test
    void aDiskThatWasNotFreedStaysOwed() {
        base.builds.owedDrops = List.of(run);
        base.builds.answer = StoreAnswer.THERE;
        base.runtime.drops = false;

        base.worker.recover();

        assertTrue(base.events.contains("drop"));
        assertTrue(base.builds.dropped.isEmpty());
    }

    /** Fails before anything is made: from the base the retry would build without the commits it was asked to go on from. */
    @Test
    void aStartWhoseStoreGivesNoAnswerFailsAndLaunchesNothing() {
        base.builds.answer = StoreAnswer.NO_ANSWER;
        base.builds.pause = Duration.ZERO;

        execute(retry());

        assertEquals(0, base.launches);
        assertEquals("RUNTIME_UNAVAILABLE", assertInstanceOf(RunResult.RunFailed.class, base.terminal).cause());
    }

    /** The launch lists them again and fails with a cause. Without a result the build would be called abandoned later. */
    @Test
    void aBuildWhoseEarlierUnitCannotBeListedStillGetsAResult() {
        base.runtime.canDrop = false;
        base.runtime.unitsUnread = new RuntimeCallFailedException("TEST the list was refused");
        base.buildResult = new RunResult.RunFailed(run, "RUNTIME_UNAVAILABLE", "TEST the list was refused", true, null, List.of());

        execute(retry());

        assertEquals(1, base.launches);
        assertEquals("TEST-previous", base.launched.execution().startFromRunId());
        assertEquals(base.buildResult, base.terminal);
    }

    @Test
    void theStoresOfACommandAreKeptBeforeItIsClaimed() {
        SealedBuildStore store = new SealedBuildStore(FakeStoredBuilds.STORE, 1, "TEST-ciphertext");
        SealedBuildStore old = new SealedBuildStore(new UUID(0, 2), 1, "TEST-ciphertext");
        base.claimFails = true;

        assertThrows(IllegalStateException.class, () -> execute(retry().withStore(store).withStartStore(old)));

        assertEquals(List.of(store, old), base.builds.learned);
    }
}
