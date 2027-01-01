package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.image.ImageRegistryConnection;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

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
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40), List.of("TEST-file"),
                Map.of("INPUT", 7L), 9));
        assertEquals("verify", store.load(id).phase());
        return id;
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

    /** Beside a new worker, an old one that may get the check too is enough to refuse. */
    @Test
    void withNoChosenWorkerEveryOneMustBeAble() throws Exception {
        workerThatSays("LOCAL");
        assertTrue(canAnyMakeImages());

        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at) VALUES ('TEST-older','DOCKER',1,1,now())");

        assertFalse(canAnyMakeImages());
        assertTrue(canMakeImages("TEST-run-worker"), "one that is chosen answers for itself");
        assertFalse(canMakeImages("TEST-older"));
        executeWith("UPDATE run_worker SET is_stopped=true WHERE worker_id='TEST-older'");
        assertTrue(canAnyMakeImages(), "a stopped one gets nothing");
    }

    /** A worker that gets no work says nothing about the check, for it and against it. */
    @Test
    void aSilentWorkerAndOneWithoutSlotsDoNotCount() throws Exception {
        workerThatSays("LOCAL");
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at) VALUES"
                + " ('TEST-silent','DOCKER',1,1,now()-interval '1 day'),('TEST-no-slots','DOCKER',0,1,now())");
        assertTrue(canAnyMakeImages());

        executeWith("UPDATE run_worker SET tool_images='LOCAL'");
        assertFalse(canMakeImages("TEST-silent"));
        assertFalse(canMakeImages("TEST-no-slots"));
    }

    private boolean canAnyMakeImages() throws SQLException {
        return canMakeImages(null);
    }

    private boolean canMakeImages(String worker) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return RunWorkers.canMakeImages(c, worker);
        }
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
