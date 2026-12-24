package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.event.WorkSourceDelivery;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.worksource.WorkSourceActivity;
import dev.codespire.worksource.WorkSourceSignal;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import jakarta.ws.rs.ServiceUnavailableException;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** Retry build of an item without plan steps, whose finished build is in a build store that may be silent. */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkRetryStoreIT extends WorkBuildStoreCase {

    @Inject WorkVerifyAcceptances acceptances;
    @Inject WorkRetryStores retryStores;
    @Inject WorkGateChannels channels;

    /** A build in this place whose checks answered {@code result}: its verify gate is open. @return the item */
    private String atTheVerifyGate(HeldIn place, Function<RunCommand.VerifyWork, RunVerification.RunWorkVerified> result)
            throws Exception {
        RunCommand.ExecuteWorkRun command = dispatch(55);
        ready(command, place);
        verifier.drain();
        verifyResults.apply(result.apply(verifies.getLast()));
        String id = itemOf(command);
        assertTheGateIsOpen(id);
        return id;
    }

    private void assertTheGateIsOpen(String id) {
        WorkItemEvent item = store.load(id);
        assertEquals("verify / waiting_approval", item.phase() + " / " + item.workflowStatus());
        assertEquals("OPEN", item.gate().state());
    }

    private WorkItemTransitions.Outcome answer(String id, boolean approve) {
        WorkGate gate = store.load(id).gate();
        return transitions.answer(gate.id(), gate.version(), "TEST-answer-" + UUID.randomUUID(), approve, "TEST answer",
                "TEST-delivery-admin");
    }

    /** Sent to a run worker, this retry would fail the item, and the build in the store would be lost to it. */
    @Test
    void aRetryIsRefusedAndTheGateStaysOpenWhileTheStoreIsSilent() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), this::failed);
        silent.add(store);

        WorkItemTransitions.Outcome refused = answer(id, true);

        assertEquals("503 build_store_silent", refused.status() + " " + refused.reason());
        assertTheGateIsOpen(id);
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id = ?", id));

        silent.clear();
        assertEquals(200, answer(id, true).status());
        dispatcher.drain();
        assertEquals(verifies.getLast().runId(), heldCommands.getLast().execution().startFromRunId());
    }

    /** A command on the ticket, as a signed delivery or a poll brings it. */
    private String commented(String id, String comment, boolean approve) {
        WorkGate gate = store(id).gate();
        WorkSourceRegistry.Source row = sources.get(source).orElseThrow();
        WorkSourceActivity activity = new WorkSourceActivity(comment, "900123",
                new WorkSourceActivity.GateAnswer(gate.id(), gate.generation(), gate.artifact(), approve)).withoutRestriction();
        return channels.tracker(row, new WorkSourceDelivery(row.repositoryId(), row.id(), null, 0, row.scm().providerType(),
                row.forgeOrigin(), row.repository(), "TEST-" + comment, new WorkSourceSignal(row.scope(), store(id).issue(), null, activity)));
    }

    /** An error here would lose the message, or stop a poll at this comment, so that nobody could stop the item from its ticket. */
    @Test
    void anApprovalOnTheTicketIsRefusedOnceAndALaterCommentStillStopsTheItem() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), this::failed);
        silent.add(store);

        assertEquals(id, commented(id, "TEST-approve", true));

        assertTheGateIsOpen(id);
        assertEquals(1, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id = ? AND delivery_id = 'TEST-approve'"
                + " AND outcome = 'command_refused:build_store_silent'", id));
        assertEquals(1, replies(id), "the person is told to comment again");

        assertEquals(id, commented(id, "TEST-reject", false));
        assertEquals("verify_stopped_by_operator", store(id).reason());
        assertEquals(1, replies(id));
    }

    private long replies(String id) throws Exception {
        return count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id = ? AND effect_class = 'reply'", id);
    }

    /** The store went silent after the answer, while the build waited for a slot. */
    @Test
    void aRetryThatWaitsIsSentWhenTheStoreAnswersAgain() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), this::failed);
        assertEquals(200, answer(id, true).status());
        int sent = heldCommands.size();
        silent.add(store);

        dispatcher.drain();

        assertEquals(sent, heldCommands.size());
        assertEquals("build / active", store(id).phase() + " / " + store(id).workflowStatus());
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id = ? AND state = 'pending'", id));

        silent.clear();
        dispatcher.drain();
        assertEquals(sent + 1, heldCommands.size());
        assertEquals(verifies.getLast().runId(), heldCommands.getLast().execution().startFromRunId());
    }

    private WorkItemEvent store(String id) {
        return store.load(id);
    }

    /** The claim refuses a row of an earlier attempt, and that needs no store. */
    @Test
    void onlyTheCurrentAttemptIsHeldBack() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), this::failed);
        assertEquals(200, answer(id, true).status());
        silent.add(store);

        assertTrue(retryStores.holdsBack(id, store(id).progress().attemptId()));
        assertFalse(retryStores.holdsBack(id, UUID.randomUUID()));
    }

    /** Somebody else answered first: the person must see that, and not a silent store. */
    @Test
    void anAnswerToAGateThatChangedIsNotRefusedForTheStore() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), this::failed);
        silent.add(store);
        WorkGate gate = store(id).gate();

        WorkItemTransitions.Outcome refused = transitions.answer(gate.id(), gate.version() + 1, "TEST-stale", true, "TEST answer",
                "TEST-delivery-admin");

        assertEquals("409 gate_changed", refused.status() + " " + refused.reason());
    }

    @Test
    void aBuildOnItsDiskIsRetriedWithoutAQuestion() throws Exception {
        silent.add(select("a"));
        String id = atTheVerifyGate(HeldIn.disk("unreachable"), this::failed);

        assertEquals(200, answer(id, true).status());
        dispatcher.drain();

        assertEquals(verifies.getLast().runId(), heldCommands.getLast().execution().startFromRunId());
        assertEquals(List.of(), asked);
    }

    /** It starts from the base. */
    @Test
    void aRetryAfterALostBuildNeedsNoStore() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), command -> unverified(command, "checkpoint_missing"));
        silent.add(store);

        assertEquals(200, answer(id, true).status());
        dispatcher.drain();

        assertNull(heldCommands.getLast().execution().startFromRunId());
        assertEquals(List.of(), asked);
    }

    @Test
    void aStopNeedsNoStore() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), this::failed);
        silent.add(store);

        assertEquals(200, answer(id, false).status());

        assertEquals("verify_stopped_by_operator", store(id).reason());
        assertEquals(List.of(), asked);
    }

    @Test
    void anAcceptanceNeedsNoStore() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), command -> unverified(command, "tool_missing"));
        silent.add(store);
        WorkGate gate = store(id).gate();

        WorkItemTransitions.Outcome accepted = acceptances.acceptUnverified(new WorkVerifyAcceptances.AcceptUnverified(gate.id(),
                gate.version(), "TEST-accept", "TEST-note", "TEST-delivery-admin"));

        assertEquals(200, accepted.status(), accepted.reason());
        assertEquals("deliver", store(id).phase());
        assertEquals(List.of(), asked);
    }

    /** Nothing can be read from it any more, so a wait for it would never end. */
    @Test
    void aRetryDoesNotWaitForADeletedStore() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), this::failed);
        silent.add(store);
        execute("UPDATE build_store SET deleted_at = now(), access_key_enc = NULL, secret_key_enc = NULL WHERE id = ?", store);

        assertEquals(200, answer(id, true).status());
        dispatcher.drain();

        assertEquals(verifies.getLast().runId(), heldCommands.getLast().execution().startFromRunId());
        assertEquals(List.of(), asked);
    }

    /** Such an outage ends soon, and the answer of the person must not be lost with it. */
    @Test
    void anApprovalOnTheTicketIsTriedAgainWhenTheTrackerIsDown() throws Exception {
        String id = atTheVerifyGate(HeldIn.disk("unreachable"), this::failed);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/55")).willReturn(aResponse().withStatus(503)));

        assertThrows(ServiceUnavailableException.class, () -> commented(id, "TEST-outage", true));

        assertTheGateIsOpen(id);
        assertEquals(0, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id = ? AND delivery_id = 'TEST-outage'", id));
    }

    /** Else a pass would leave the slot empty that another build waits for. */
    @Test
    void aBuildThatIsHeldBackTakesNoSlot() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), this::failed);
        assertEquals(200, answer(id, true).status());
        silent.add(store);

        assertFalse(builds.dispatch(new FactoryTurn(store(id).progress().attemptId(), counts -> true)));
    }

    /** The claim refuses the row, and that needs no store. */
    @Test
    void aSuspendedItemIsNotHeldBack() throws Exception {
        UUID store = select("a");
        String id = atTheVerifyGate(HeldIn.store(store), this::failed);
        assertEquals(200, answer(id, true).status());
        silent.add(store);

        control.suspend(id, "scm", "TEST-takeover", "TEST-human", null);

        assertEquals("build / suspended", store(id).phase() + " / " + store(id).workflowStatus());
        assertFalse(retryStores.holdsBack(id, store(id).progress().attemptId()));
    }
}
