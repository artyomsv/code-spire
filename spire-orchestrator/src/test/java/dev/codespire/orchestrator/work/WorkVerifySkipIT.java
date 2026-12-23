package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An item with no check commands (artyomsv/code-spire#615): under verify {@code auto} it goes on unverified with nobody
 * asked and no run worker involved; any other mode still asks a person.
 */
@QuarkusTest
@TestSecurity(user = "TEST-skip-admin", roles = "spire-admin")
class WorkVerifySkipIT extends WorkPreparedFixture {
    @Inject RunResultSaga saga;
    @Inject FactoryQueue queue;

    /** The commands the next item binds. */
    private List<String> checks = List.of();

    @Override
    WorkPreparation preparation(String actor) {
        WorkPreparation prepared = super.preparation(actor);
        return new WorkPreparation(prepared.specification(), prepared.plan(), prepared.baseBranch(), prepared.baseCommit(), prepared.harness(),
                prepared.model(), actor, WorkPreparation.VERIFY_BINDING, null, null, checks, 60);
    }

    private String built(String profile, int number) throws Exception {
        String id = admit(profile, number);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        return id;
    }

    /** TEST-verify-approve: autonomous, but verify waits for a person. */
    private void verifyApproveProfile() {
        Map<WorkPolicy.Phase, String> modes = new EnumMap<>(WorkPolicy.Phase.class);
        for (WorkPolicy.Phase phase : WorkPolicy.Phase.values()) modes.put(phase, switch (phase) {
            case DELIVER -> "pr"; case LAND -> "auto_if_green"; case VERIFY -> "approve"; default -> "auto";
        });
        UUID id = UUID.randomUUID();
        extraProfiles.add(id);
        WorkPolicy.Profile profile = policies.createVersion(new WorkPolicy.Profile(id, "TEST-verify-approve-" + id, 1,
                1_700_000_000 + Math.abs(id.hashCode() % 100_000_000), modes, new WorkPolicyLimits(3600, 5, 20, 7200, 2_000_000, 40, Set.of())));
        Map<String, WorkPolicyRegistry.Pin> mapping = new HashMap<>();
        profiles.forEach((name, known) -> mapping.put("TEST-" + name, new WorkPolicyRegistry.Pin(known.id(), 1)));
        mapping.put("TEST-verify-approve", new WorkPolicyRegistry.Pin(profile.id(), 1));
        policies.save(repository, new WorkPolicyRegistry.Input(policies.get(repository).revision(),
                new WorkPolicyRegistry.Pin(profiles.get("autonomous").id(), 1), mapping));
    }

    /** There is nothing to run, so neither a slot nor a worker is needed. */
    @Test
    void aCheckWithNoCommandsIsAnsweredWithNoWorker() throws Exception {
        String id = built("autonomous", 98);
        workerWithSlots(0);
        executeWith("UPDATE run_worker SET build_slots=0");
        assertEquals(List.of(), queueKinds(), "it has no place in the order");

        queue.pass();

        assertEquals("deliver", store.load(id).phase());
        assertEquals(0, verifies.size());
    }

    /** A row from before the queue says that it needs a slot; its claim knows better. */
    @Test
    void anOlderCheckWithNoCommandsIsAnsweredWithNoWorkerToo() throws Exception {
        String id = built("autonomous", 99);
        workerWithSlots(0);
        executeWith("UPDATE run_worker SET build_slots=0");
        executeWith("UPDATE work_verify_effect SET needs_slot=true WHERE work_item_id=?", id);

        queue.pass();

        assertEquals("deliver", store.load(id).phase());
    }

    @Test
    void withNoChecksAndVerifyAutoTheBuildGoesOnUnverified() throws Exception {
        String id = built("autonomous", 94);
        assertEquals("verify", store.load(id).phase());

        verifier.drain();

        WorkItemEvent item = store.load(id);
        assertEquals("deliver", item.phase());
        assertEquals("active", item.workflowStatus());
        assertTrue(verifies.isEmpty(), "there is nothing to run, so no run worker is asked");
        assertEquals(WorkVerification.Outcome.UNVERIFIED, item.progress().execution().verification().outcome());
        assertTrue(item.progress().execution().acceptance().byPolicy(), "no person is named");
        assertEquals(1, item.progress().steps());
        assertEquals(0, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND phase='verify'", id));
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=? AND state='applied'", id));
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
        assertEquals(1, WorkItemMilestones.of(store.history(id)).stream().filter(entry -> "VERIFY_SKIPPED".equals(entry.type())).count());
    }

    @Test
    void withNoChecksAndVerifyApproveAPersonIsAsked() throws Exception {
        verifyApproveProfile();
        String id = built("verify-approve", 95);
        WorkGate permission = store.load(id).gate();
        assertEquals("approval_required", store.load(id).reason());
        assertEquals(200, transitions.answer(permission.id(), permission.version(), "TEST-permit", true, null, "TEST-skip-admin").status());

        verifier.drain();

        WorkItemEvent item = store.load(id);
        assertEquals("verify", item.phase());
        assertEquals("waiting_approval", item.workflowStatus());
        assertEquals("verify_unverified", item.reason());
        assertEquals("OPEN", item.gate().state());
        assertNull(item.progress().execution().acceptance());
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    /** A skip never goes past a bound text that changed: the item waits, as after a pass, and nothing is delivered. */
    @Test
    void aSkipWithChangedTextsWaitsForThemInsteadOfDelivering() throws Exception {
        String id = built("autonomous", 97);
        stubArtifact(71, 57001, "TEST-replaced specification");

        verifier.drain();

        WorkItemEvent item = store.load(id);
        assertEquals("awaiting_input", item.workflowStatus());
        assertEquals("artifacts_changed", item.reason());
        assertEquals("ARTIFACTS_REQUIRED", item.milestone());
        assertTrue(item.progress().execution().acceptance().byPolicy());
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    /** The item's own commands decide: an item that has checks is never skipped on the word of a worker. */
    @Test
    void aReportOfNoChecksForAnItemThatHasSomeAsksAPerson() throws Exception {
        checks = CHECKS;
        String id = built("autonomous", 96);
        verifier.drain();
        assertEquals(1, verifies.size());

        verifyResults.apply(unverified(verifies.getLast(), "no_checks_declared"));

        assertEquals("verify", store.load(id).phase());
        assertEquals("verify_unverified", store.load(id).reason());
    }
}
