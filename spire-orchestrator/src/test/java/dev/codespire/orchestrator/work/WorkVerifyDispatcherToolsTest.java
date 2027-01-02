package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.image.ImageRegistryConnection;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks with tools on their way to a run worker: only one that can make their images may get them. */
@QuarkusTest
@TestSecurity(user = "TEST-accept-admin", roles = "spire-admin")
class WorkVerifyDispatcherToolsTest extends WorkVerifyToolsFixture {

    private static final String SECRET = "TEST-secret-never-shown";

    @Inject
    EncryptionService encryption;

    @Inject
    WorkVerifyAcceptances acceptances;

    @Inject
    WorkHostWait hostWait;

    /** The first one that is saved is selected. */
    private static void selectARegistry() {
        given().contentType("application/json")
                .body(Map.of("address", "registry.invalid", "path", "team", "username", "TEST-robot", "secret", SECRET))
                .post("/api/settings/image-registries").then().statusCode(200);
    }

    @Test
    void aCheckWithToolsGoesToAWorkerThatCanMakeItsImage() throws Exception {
        workerThatSays("LOCAL");
        built(201);

        verifier.drain();

        assertEquals(List.of(JDK), verifies.getLast().images());
        assertNull(verifies.getLast().registry(), "none is selected, and the worker decides what that means");
    }

    /** A partition can move to an older worker after the send. That one refuses a limit over its maximum. */
    @Test
    void anOlderWorkerThatGetsItAfterAllRefusesItAndTheRowHasTheRealLimit() throws Exception {
        workerThatSays("LOCAL");
        built(207);

        verifier.drain();

        RunCommand.VerifyWork sent = verifies.getLast();
        assertEquals(Long.MAX_VALUE, sent.timeoutSeconds());
        assertFalse(sent.hasNoLimit());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND sent_limit_seconds=?"
                + " AND expires_at=sent_at+make_interval(secs => sent_limit_seconds+900)", sent.attemptId(), sent.limitSeconds()));
    }

    @Test
    void anOldWorkerNeverGetsACheckWithTools() throws Exception {
        workerThatSays(null);
        String id = built(202);

        verifier.drain();

        assertEquals(List.of(), verifies, "it would run the check in the agent image");
        assertUnavailable(id);
    }

    /** No worker is known, so nobody said that it can. A worker that is not heard of is of a very old version. */
    @Test
    void anUnknownWorkerNeverGetsACheckWithTools() throws Exception {
        String id = built(203);

        verifier.drain();

        assertEquals(List.of(), verifies);
        assertUnavailable(id);
    }

    /**
     * docs/HISTORY.md, before a rollback: an old version cannot load such an item, whatever became of it since. The row loses
     * the reason when its result is applied, so a query on the reason would find none.
     */
    @Test
    void theQueryBeforeARollbackListsEachItemWhoseImageWasUnavailable() throws Exception {
        workerThatSays(null);
        String id = built(216);
        verifier.drain();
        assertUnavailable(id);
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=? AND state='applied' AND reason IS NULL", id));
        assertEquals(1, listedBeforeARollback(id));

        WorkGate gate = store.load(id).gate();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-retry", true, null, "TEST-accept-admin").status());
        executeWith("UPDATE run_worker SET tool_images='LOCAL'");
        checkpoint();
        verifyPassed(id);
        assertTrue(store.load(id).progress().execution().verification().passed());
        assertEquals(1, listedBeforeARollback(id), "its history still has the reason");

        for (String end : List.of("completed", "retired")) {
            executeWith("UPDATE work_item SET workflow_status=? WHERE id=?", end, id);
            assertEquals(1, listedBeforeARollback(id), end);
        }

        String passed = built(217);
        verifyPassed(passed);
        assertEquals(0, listedBeforeARollback(passed), "an old version can load it");
    }

    private long listedBeforeARollback(String id) throws Exception {
        String query = GuideText.of("docs/HISTORY.md").part("## Tools of each check in the build setup", "**After the rollback**")
                .blocks("").get(1).replace(";", "");
        return count("SELECT count(*) FROM (" + query + ") listed WHERE work_item_id=?", id);
    }

    @Test
    void anOldWorkerStillGetsAPlainCheck() throws Exception {
        tools = List.of();
        workerThatSays(null);
        selectARegistry();
        built(204);

        verifier.drain();

        assertFalse(verifies.getLast().hasTools());
        assertNull(verifies.getLast().toolsTimeoutSeconds());
        assertTrue(verifies.getLast().timeoutSeconds() < Long.MAX_VALUE, "it goes out as it always did");
        assertNull(verifies.getLast().registry(), "a check that needs no image does not get the login");
    }

    @Test
    void theSelectedRegistryGoesWithTheCheckAndOpensForItsRunOnly() throws Exception {
        selectARegistry();
        workerThatSays("REGISTRY_REQUIRED");
        built(205);

        verifier.drain();

        RunCommand.VerifyWork sent = verifies.getLast();
        ImageRegistryConnection open = mapper.readValue(encryption.decryptString(sent.registry().connection(),
                SealedImageRegistry.aadForRun(sent.runId())), ImageRegistryConnection.class);
        assertEquals("registry.invalid", open.host());
        assertEquals(SECRET, open.secret());
        assertThrows(IllegalStateException.class, () -> encryption.decryptString(sent.registry().connection(),
                SealedImageRegistry.aadForRun("TEST-another-run")));
    }

    @Test
    void theWorkerThatMakesImagesGetsItAlsoWhenAnOlderOneHasMoreRoom() throws Exception {
        anOlderWorkerAndAMaker();
        String id = built(208);
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND needs_images", checkOf(id)));

        verifier.drain();

        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND dispatched_to='TEST-maker'", checkOf(id)));
    }

    @Test
    void anOlderWorkerWithRoomGetsAPlainCheckBesideAFullMaker() throws Exception {
        tools = List.of();
        anOlderWorkerAndAMaker();
        theMakerIsFull();
        String id = built(209);
        assertEquals(0, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND needs_images", checkOf(id)));

        verifier.drain();

        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND dispatched_to='TEST-run-worker'", checkOf(id)));
    }

    private interface Meanwhile {
        void happens() throws Exception;
    }

    /** An orchestrator to which this happens after it decided the answer of a check, and before it stores it. */
    private WorkVerifyDispatcher interruptedBeforeItStores(Meanwhile meanwhile) {
        WorkVerifyDispatcher first = new WorkVerifyDispatcher();
        first.dataSource = dataSource;
        first.store = store;
        first.slots = factorySlots;
        first.results = new WorkVerifyResults() {
            @Override
            void applyUnsent(RunVerification.RunWorkVerified answer) {
                interrupt();
                verifyResults.applyUnsent(answer);
            }

            @Override
            public void apply(RunVerification.RunWorkVerified answer) {
                interrupt();
                verifyResults.apply(answer);
            }

            private void interrupt() {
                try {
                    meanwhile.happens();
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            }
        };
        return first;
    }

    /** A worker that makes images comes between the two, and another orchestrator sends the check to it. */
    @ParameterizedTest
    @ValueSource(ints = {214, 215})
    void anAnswerThatWasDecidedBeforeTheSendDoesNotEndTheCheck(int number) throws Exception {
        workerThatSays(null);
        String id = built(number);
        UUID check = checkOf(id);
        WorkVerifyDispatcher first = interruptedBeforeItStores(() -> {
            workerThatSays("LOCAL");
            assertTrue(verifier.dispatch(check));
        });

        if (number == 214) {
            first.settle(check, null);
        } else {
            assertFalse(first.dispatch(EffectDrain.turn(check)));
        }

        assertEquals(1, verifies.size(), "the case this test is for");
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='sent' AND result IS NULL", check));
        assertEquals("active", store.load(id).workflowStatus());
    }

    /** While it is full the check waits. When it stops or goes silent there is nobody to wait for, and the wait ends. */
    @ParameterizedTest
    @CsvSource({"210, is_stopped=true", "211, seen_at=now()-interval '5 minutes'"})
    void aCheckWaitsForAFullMakerUntilThatOneIsGone(int number, String gone) throws Exception {
        anOlderWorkerAndAMaker();
        theMakerIsFull();
        String id = built(number);

        assertThrows(NoRoomOnItsHost.class, () -> verifier.dispatch(checkOf(id)));
        checks.settle(checkOf(id), null);
        assertEquals("active", store.load(id).workflowStatus(), "it still waits");

        executeWith("UPDATE run_worker SET " + gone + " WHERE worker_id='TEST-maker'");
        checks.settle(checkOf(id), null);

        assertEquals(List.of(), verifies);
        assertUnavailable(id);
    }

    /** It is at work and owns no partition, so no command can reach it. That wait has the limit of a host that is away. */
    @Test
    void theWaitForAMakerWithoutAPartitionEndsToo() throws Exception {
        anOlderWorkerAndAMaker();
        executeWith("UPDATE run_worker SET partitions='{}' WHERE worker_id='TEST-maker'");
        String id = built(212);
        executeWith("UPDATE work_verify_effect SET waits_for_host_since=now()-interval '1 day' WHERE attempt_id=?", checkOf(id));

        hostWait.pass(view.find());

        assertEquals("waiting_approval", store.load(id).workflowStatus());
        assertEquals("verify_could_not_run", store.load(id).progress().execution().verification().reason());
    }

    @Test
    void aPersonMayAcceptAnImageThatIsUnavailable() throws Exception {
        workerThatSays(null);
        String id = built(206);
        verifier.drain();
        assertUnavailable(id);

        WorkItemEvent waiting = store.load(id);
        WorkItemTransitions.Outcome outcome = acceptances.acceptUnverified(new WorkVerifyAcceptances.AcceptUnverified(
                waiting.gate().id(), waiting.gate().version(), "TEST-accept", "TEST-the registry is away", "TEST-accept-admin"));

        assertEquals(200, outcome.status(), outcome.reason());
        assertEquals("deliver", store.load(id).phase());
    }
}
