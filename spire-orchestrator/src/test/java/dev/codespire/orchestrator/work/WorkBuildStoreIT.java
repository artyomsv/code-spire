package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A build that is in a build store: what is sent with it and how its delivery waits. */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkBuildStoreIT extends WorkBuildStoreCase {

    @jakarta.inject.Inject WorkDeliveryStores stored;

    @Test
    void checkpointAvailabilityUsesTheStoreThatHoldsTheBundle() throws Exception {
        UUID prior = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        ready(command, HeldIn.store(prior));
        select("b");
        assertTrue(stored.checkpointAvailable(command.runId()));
        silent.add(prior);
        assertFalse(stored.checkpointAvailable(command.runId()));
    }

    @Test
    void aBuildIsSentWithTheSelectedStoreAndRemembersThatItAsked() throws Exception {
        UUID store = select("a");

        RunCommand.ExecuteWorkRun command = dispatch(55);

        assertEquals(store, command.store().id());
        assertEquals(SECRET_KEY, opened(command.store(), command.runId()).secretKey());
        assertNull(command.startStore());
        assertFalse(command.toString().contains(SECRET_KEY));
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id = ? AND asked_store_id = ?", command.runId(), store));
    }

    @Test
    void withDiskSelectedNothingIsSent() throws Exception {
        select("a");
        selectDisk();

        RunCommand.ExecuteWorkRun command = dispatch(55);

        assertNull(command.store());
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id = ? AND asked_store_id IS NULL", command.runId()));
    }

    /** The keyset of the installation was replaced. The run page must not say that disk was selected. */
    @Test
    void aSelectedStoreWhoseKeysCannotBeReadIsNamedOnTheRun() throws Exception {
        UUID store = select("a");
        execute("UPDATE build_store SET secret_key_enc = access_key_enc WHERE id = ?", store);

        RunCommand.ExecuteWorkRun command = dispatch(55);

        assertNull(command.store());
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id = ? AND asked_store_id = ?", command.runId(), store));
        assertNull(runs.find(command.runId()).orElseThrow().publication().heldWhy(), "it is not finished");
        selectDisk();
        given().get(SETTING).then().body("earlier[0].waitingBuilds", equalTo(0));
        ready(command, HeldIn.disk(null));
        assertEquals("DISK", runs.find(command.runId()).orElseThrow().publication().heldIn());
        assertEquals("keys_unreadable", runs.find(command.runId()).orElseThrow().publication().heldWhy());
    }

    /** The check and the delivery need the store that has the build, whatever is selected by then. */
    @Test
    void aBuildIsReadFromTheStoreThatHasItAfterASwitch() throws Exception {
        UUID old = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID selected = select("b");
        assertNotEquals(old, selected);

        UUID attempt = deliverable(command, old);
        assertEquals(old, verifies.getLast().store().id());
        assertEquals("a", opened(verifies.getLast().store(), command.runId()).pathPrefix());
        delivery.advance(attempt);

        assertEquals(old, permits.getLast().store().id());
        assertEquals("a", opened(permits.getLast().store(), command.runId()).pathPrefix());
    }

    @Test
    void aBuildOnADiskIsCheckedAndDeliveredWithoutAStore() throws Exception {
        select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        ready(command, HeldIn.disk(HeldIn.NOT_SUPPORTED));

        UUID attempt = verifyPassed(itemOf(command));
        delivery.advance(attempt);

        assertNull(verifies.getLast().store());
        assertNull(permits.getLast().store());
        var publication = runs.find(command.runId()).orElseThrow().publication();
        assertEquals("DISK", publication.heldIn());
        assertEquals(HeldIn.NOT_SUPPORTED, publication.heldWhy());
    }

    /** An older run worker says nothing: the build is on its disk, and the page says that a store was asked for. */
    @Test
    void aReadyWithoutAPlaceMeansDisk() throws Exception {
        select("a");
        RunCommand.ExecuteWorkRun asked = dispatch(55);
        assertNull(runs.find(asked.runId()).orElseThrow().publication().heldIn(), "it is not finished");
        ready(asked, null);
        selectDisk();
        given().get(SETTING).then().body("earlier[0].waitingBuilds", equalTo(0));
        RunCommand.ExecuteWorkRun plain = dispatch(56);
        ready(plain, null);

        assertEquals("DISK", runs.find(asked.runId()).orElseThrow().publication().heldIn());
        assertEquals("not_said", runs.find(asked.runId()).orElseThrow().publication().heldWhy());
        assertEquals("DISK", runs.find(plain.runId()).orElseThrow().publication().heldIn());
        assertNull(runs.find(plain.runId()).orElseThrow().publication().heldWhy());
    }

    /** Only the run worker knows whether the disk has the build, so a silent store does not hold back the first permit. */
    @Test
    void aBuildInASilentStoreIsStillSentToTheRunWorkerThatMayHaveItOnDisk() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID attempt = deliverable(command, store);
        silent.add(store);

        delivery.advance(attempt);

        assertEquals(1, permits.size());
        assertEquals(1, effects(attempt, "state = 'publishing' AND reason IS NULL"));
        assertEquals(List.of(), bell(), "nothing waits for the store");
        pushed(command);
        delivery.advance(attempt);
        assertEquals(1, effects(attempt, "state NOT IN ('pending', 'publishing', 'refused')"));
        assertTrue(cancelled.isEmpty());
    }

    private void pushed(RunCommand.ExecuteWorkRun command) {
        saga.on(new RunResult.RunFinished(command.runId(), "refs/heads/" + command.execution().branch(), List.of("TEST-result"),
                List.of(), Map.of("INPUT", 7L), false, List.of()));
    }

    /** The run worker has no disk to publish from and gets no answer from the store. */
    @Test
    void afterTheRunWorkerGaveThePermitBackTheDeliveryWaitsForTheStoreAndGoesOnLater() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID attempt = deliverable(command, store);
        delivery.advance(attempt);
        assertEquals(List.of(), bell(), "a delivery that waits for nothing");
        saga.on(new RunWorkStoreUnavailable(command.runId(), attempt, permits.getLast().permit().issuedAt()));
        silent.add(store);

        delivery.advance(attempt);
        delivery.advance(attempt);

        assertEquals(1, permits.size(), "no other permit was sent");
        assertTrue(cancelled.isEmpty());
        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'build_store_unavailable'"));
        assertEquals("active", store(command).workflowStatus());
        assertEquals("awaiting_delivery", runs.find(command.runId()).orElseThrow().status());
        assertEquals(List.of(store.toString()), bell().stream().map(AttentionView::subject).toList());

        silent.clear();
        delivery.advance(attempt);
        assertEquals(2, permits.size());
        assertEquals(1, bell().size(), "the run worker may have no answer either");
        pushed(command);
        delivery.advance(attempt);
        assertEquals(List.of(), bell());
        assertTrue(cancelled.isEmpty());
    }

    private dev.codespire.contract.work.WorkItemEvent store(RunCommand.ExecuteWorkRun command) {
        return store.load(itemOf(command));
    }

    @Test
    void whenOnlyTheRunWorkerHasNoAnswerItsPermitIsTakenBackAndNothingIsCancelled() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID attempt = deliverable(command, store);
        delivery.advance(attempt);
        Instant first = permits.getLast().permit().issuedAt();

        saga.on(new RunWorkStoreUnavailable(command.runId(), attempt, first));

        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'build_store_unavailable'"));
        assertEquals(Set.of(store), silent, "this service does not send another permit at once");
        assertEquals("awaiting_delivery", runs.find(command.runId()).orElseThrow().status());
        assertEquals("active", store(command).workflowStatus());
        delivery.advance(attempt);
        assertEquals(1, permits.size());

        silent.clear();
        delivery.advance(attempt);
        assertEquals(2, permits.size());
        assertNotEquals(first, permits.getLast().permit().issuedAt());
        saga.on(new RunWorkStoreUnavailable(command.runId(), attempt, first));
        assertEquals(1, effects(attempt, "state = 'publishing'"), "a late message took back a newer permit");
        assertEquals(Set.of(), silent, "a late message says nothing about the store as it is now");
        assertTrue(cancelled.isEmpty());
    }

    /** Seen live on 2026-12-24: the bell named the silent store and the item said only that the phase has started. */
    @Test
    void theItemSaysThatItsDeliveryWaitsForTheStore() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID attempt = deliverable(command, store);
        delivery.advance(attempt);
        shownOnItem(command, null);

        try (NoticeTap tap = NoticeTap.listen()) {
            saga.on(new RunWorkStoreUnavailable(command.runId(), attempt, permits.getLast().permit().issuedAt()));
            assertTrue(tap.drain(Duration.ofMillis(500)).contains(itemOf(command)), "an open page is not told");
            shownOnItem(command, "build_store_unavailable");
            delivery.advance(attempt);
            assertFalse(tap.drain(Duration.ofMillis(500)).contains(itemOf(command)), "one more try changes nothing on the page");
        }

        silent.clear();
        delivery.advance(attempt);
        assertEquals(1, effects(attempt, "state = 'publishing'"));
        shownOnItem(command, "build_store_unavailable"); // Until the push: the run worker may have no answer either.
        pushed(command);
        delivery.advance(attempt);
        shownOnItem(command, null);
    }

    /** Otherwise a store that never comes back keeps the bell on for work that nobody wants. */
    @Test
    void aDeliveryOfAnItemThatWasTakenOverDoesNotWaitForTheStore() throws Exception {
        UUID store = select("a");
        RunCommand.ExecuteWorkRun command = dispatch(55);
        UUID attempt = deliverable(command, store);
        control.suspend(itemOf(command), "tracker", "TEST-takeover", "900123", null);
        execute("UPDATE work_delivery_effect SET state = 'pending', reason = 'build_store_unavailable' WHERE attempt_id = ?", attempt);
        silent.add(store);

        delivery.advance(attempt);

        assertEquals(1, effects(attempt, "state = 'refused'"));
        assertEquals(List.of(), bell());
    }
}
