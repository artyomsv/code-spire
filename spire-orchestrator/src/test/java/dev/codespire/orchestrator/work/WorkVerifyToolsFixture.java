package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.RunResultSaga;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

abstract class WorkVerifyToolsFixture extends WorkPreparedFixture {

    static final CheckImage JDK = new CheckImage("registry.invalid/test/base@sha256:" + "0".repeat(64),
            List.of(new ToolBlock("jdk21", "registry.invalid/test/jdk21@sha256:" + "1".repeat(64),
                    List.of("/opt/spire/tools/jdk/21/bin"), Map.of())));

    @Inject
    RunResultSaga saga;

    @Inject
    FactoryQueueView view;

    /** What the checks of the next prepared item run in. */
    List<CheckImage> tools = List.of(JDK);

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
    void workerThatSays(String toolImages) throws SQLException {
        workerWithSlots(3);
        executeWith("UPDATE run_worker SET tool_images=?", toolImages);
    }

    String built(int number) throws Exception {
        String id = admit("autonomous", number);
        register(id);
        checkpoint();
        assertEquals("verify", store.load(id).phase());
        return id;
    }

    /** The build that waits is sent, and it reaches its checkpoint. */
    void checkpoint() {
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40), List.of("TEST-file"),
                Map.of("INPUT", 7L), 9));
    }

    void assertUnavailable(String id) {
        WorkItemEvent item = store.load(id);
        assertEquals("waiting_approval", item.workflowStatus());
        assertEquals("check_image_unavailable", item.progress().execution().verification().reason());
    }

    /** An older worker with much room, and one that makes images. Each reads a partition of its own. */
    void anOlderWorkerAndAMaker() throws SQLException {
        workerWithSlots(9);
        executeWith("UPDATE run_worker SET partitions='{0}'");
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,partitions,tool_images)"
                + " VALUES ('TEST-maker','DOCKER',1,1,now(),'{1}','LOCAL')");
    }

    void theMakerIsFull() throws SQLException {
        executeWith("INSERT INTO run_worker_hold(worker_id,hold_id,is_held,seen_at) VALUES ('TEST-maker','TEST-other-work',true,now())");
    }

    UUID checkOf(String id) {
        return store.load(id).progress().attemptId();
    }
}
