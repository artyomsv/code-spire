package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.image.ImageRegistryConnection;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.RunResultSaga;
import dev.codespire.orchestrator.readmodel.ReadSnapshot;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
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
class WorkVerifyDispatcherToolsTest extends WorkPreparedFixture {

    private static final CheckImage JDK = new CheckImage("registry.invalid/test/base@sha256:" + "0".repeat(64),
            List.of(new ToolBlock("jdk21", "registry.invalid/test/jdk21@sha256:" + "1".repeat(64),
                    List.of("/opt/spire/tools/jdk/21/bin"), Map.of())));

    private static final String SECRET = "TEST-secret-never-shown";

    @Inject
    RunResultSaga saga;

    @Inject
    EncryptionService encryption;

    @Inject
    WorkVerifyAcceptances acceptances;

    @Inject
    WorkHostWait hostWait;

    @Inject
    FactoryQueueView view;

    @Inject
    ReadSnapshot snapshots;

    /** What the checks of the next prepared item run in. */
    private List<CheckImage> tools = List.of(JDK);

    @BeforeEach
    @AfterEach
    void noRegistry() throws SQLException {
        executeWith("DELETE FROM image_registry");
    }

    @Override
    WorkPreparation preparation(String actor) {
        return super.preparation(actor).withCheckImages(tools);
    }

    /** One worker that says how it makes images, or nothing as an older one does. */
    private void workerThatSays(String toolImages) throws SQLException {
        workerWithSlots(3);
        executeWith("UPDATE run_worker SET tool_images=?", toolImages);
    }

    /** The first one that is saved is selected. */
    private static void selectARegistry() {
        given().contentType("application/json")
                .body(Map.of("address", "registry.invalid", "path", "team", "username", "TEST-robot", "secret", SECRET))
                .post("/api/settings/image-registries").then().statusCode(200);
    }

    private String built(int number) throws Exception {
        String id = admit("autonomous", number);
        register(id);
        checkpoint();
        assertEquals("verify", store.load(id).phase());
        return id;
    }

    /** The build that waits is sent, and it reaches its checkpoint. */
    private void checkpoint() {
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40), List.of("TEST-file"),
                Map.of("INPUT", 7L), 9));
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

    private void assertUnavailable(String id) {
        WorkItemEvent item = store.load(id);
        assertEquals("waiting_approval", item.workflowStatus());
        assertEquals("check_image_unavailable", item.progress().execution().verification().reason());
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

    /** An older worker with much room, and one that makes images. Each reads a partition of its own. */
    private void anOlderWorkerAndAMaker() throws SQLException {
        workerWithSlots(9);
        executeWith("UPDATE run_worker SET partitions='{0}'");
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,partitions,tool_images)"
                + " VALUES ('TEST-maker','DOCKER',1,1,now(),'{1}','LOCAL')");
    }

    private void theMakerIsFull() throws SQLException {
        executeWith("INSERT INTO run_worker_hold(worker_id,hold_id,is_held,seen_at) VALUES ('TEST-maker','TEST-other-work',true,now())");
    }

    private UUID checkOf(String id) {
        return store.load(id).progress().attemptId();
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

    private class CountedSlots extends FactorySlots {
        int reads;

        @Override
        public Usage usage(Connection c) throws SQLException {
            reads++;
            return factorySlots.usage(c);
        }
    }

    /** With room on the older worker the pass skips these rows. Otherwise they stay in the order. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void waitingForABusyMakerCostsOneCountForThePass(boolean olderHasRoom) throws Exception {
        anOlderWorkerAndAMaker();
        theMakerIsFull();
        var attempts = List.of(checkOf(built(218)), checkOf(built(219)), checkOf(built(220)));
        if (!olderHasRoom) {
            executeWith("UPDATE run_worker SET is_stopped=true WHERE worker_id='TEST-run-worker'");
        }

        CountedSlots counted = new CountedSlots();
        List<UUID> settled = new ArrayList<>();
        WorkVerifyDispatcher waiting = new WorkVerifyDispatcher() {
            @Override public boolean dispatch(FactoryTurn turn) {
                throw new AssertionError("No claim expected for " + turn.attemptId());
            }

            @Override void settle(UUID attempt, FactorySlots.Usage snapshot) {
                assertEquals(olderHasRoom, snapshot.free() > 0);
                super.settle(attempt, snapshot);
                settled.add(attempt);
            }
        };
        waiting.dataSource = dataSource;
        waiting.store = store;
        waiting.results = verifyResults;
        waiting.slots = counted;

        FactoryQueue pass = new FactoryQueue();
        pass.checks = waiting;
        pass.rows = queueRows;
        pass.topic = TestTopics.of(PARTITIONS);
        pass.view = new FactoryQueueView();
        pass.view.snapshots = snapshots;
        pass.view.slots = counted;
        pass.starts = new WorkStarts() { @Override void fill() { } };
        pass.hostWait = new WorkHostWait() { @Override void pass(FactoryQueueView.Found found) { } };
        // Exclude the independent read that refreshes the screens after the pass.
        pass.notices = new FactoryQueueNotices() {
            @Override synchronized void found(FactorySlots.Usage usage, Collection<FactoryOrder.Pending> rows) { }
            @Override synchronized void tell() { }
        };
        pass.pass();

        assertEquals(1, counted.reads);
        assertEquals(attempts.size(), settled.size());
        assertTrue(settled.containsAll(attempts));
        assertTrue(verifies.isEmpty());
        for (UUID attempt : attempts) {
            assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='pending'", attempt));
        }
    }

    @Test
    void aMakerThatArrivesAfterTheCountPreventsARefusal() throws Exception {
        workerThatSays(null);
        UUID check = checkOf(built(221));
        var snapshot = view.find().usage();
        assertTrue(snapshot.lacksAMaker(new SlotNeeds(null, true)));
        executeWith("UPDATE run_worker SET tool_images='LOCAL'");

        checks.settle(check, snapshot);

        assertTrue(verifies.isEmpty());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='pending'", check));
        assertTrue(verifier.dispatch(check));
        checks.settle(check, snapshot);
        assertEquals(1, verifies.size());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='sent'", check));
    }

    @Test
    void settlementUsesTheCurrentBuildHostAndCommandEvenWhenTheRowSaysNoTools() throws Exception {
        anOlderWorkerAndAMaker();
        String id = built(222);
        UUID check = checkOf(id);
        executeWith("UPDATE run_worker SET host=CASE WHEN worker_id='TEST-maker' THEN ? ELSE ? END",
                HostReports.HOST_A, HostReports.HOST_B);
        executeWith("UPDATE work_verify_effect SET needs_images=false WHERE attempt_id=?", check);
        var snapshot = view.find().usage();
        assertFalse(snapshot.lacksAMaker(new SlotNeeds(null, true)));
        executeWith("UPDATE factory_run SET held_host=? WHERE run_id=?", HostReports.HOST_B, heldCommands.getLast().runId());

        checks.settle(check, snapshot);

        assertUnavailable(id);
        assertTrue(verifies.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aClaimChecksTheLastSlotAndTheOrderAgain(boolean slotTaken) throws Exception {
        workerThatSays("LOCAL");
        UUID first = checkOf(built(223));
        UUID second = checkOf(built(224));
        workerWithSlots(1);
        executeWith("UPDATE run_worker SET tool_images='LOCAL'");
        var found = view.find();
        assertEquals(1, found.usage().free(new SlotNeeds(null, true)));

        var order = new FactoryOrder(found.pending(), found.usage().byRepository(), found.usage().now());
        var picked = order.next().orElseThrow();
        UUID other = picked.attemptId().equals(first) ? second : first;
        var turn = new FactoryTurn(picked.attemptId(), now -> order.isStillFirst(picked, now),
                () -> new KnownPartitions(PARTITIONS), picked.needs());

        if (slotTaken) {
            assertTrue(verifier.dispatch(other));
        } else {
            executeWith("UPDATE work_verify_effect SET created_at=now()-interval '1 hour' WHERE attempt_id=?", other);
        }
        assertThrows(NoFreeSlot.class, () -> checks.dispatch(turn));

        assertEquals(slotTaken ? 1 : 0, verifies.size());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='pending'", picked.attemptId()));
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

    /** The column is for the order and the line on the screen. The claim reads the command. */
    @Test
    void aWrongColumnDoesNotSendACheckToAnOlderWorker() throws Exception {
        anOlderWorkerAndAMaker();
        theMakerIsFull();
        String id = built(213);
        executeWith("UPDATE work_verify_effect SET needs_images=false WHERE attempt_id=?", checkOf(id));

        assertThrows(NoRoomOnItsHost.class, () -> verifier.dispatch(checkOf(id)));

        assertEquals(List.of(), verifies);
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='pending'", checkOf(id)));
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
