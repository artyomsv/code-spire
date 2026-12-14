package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.scm.github.SupersededCancellations.WorkflowRun;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Only a cancelled run that a newer run of the same check replaced is dropped (stukans/monorepo#1912). */
class SupersededCancellationsTest {
    private static final long OLD_SUITE = 900300;
    private static final long NEW_SUITE = 900301;
    private static final long OTHER_WORKFLOW_SUITE = 900302;
    /** Both suites of one workflow, the third of another: the shape read live from stukans/monorepo af8bbec. */
    private static final Map<Long, WorkflowRun> WORKFLOWS = Map.of(OLD_SUITE, completed(1, 900400, "success"),
            NEW_SUITE, completed(2, 900400, "success"), OTHER_WORKFLOW_SUITE, completed(3, 900401, "success"));

    private static WorkflowRun completed(long id, long workflow, String conclusion) {
        return new WorkflowRun(id, workflow, "completed", conclusion);
    }

    private final ObjectMapper mapper = new ObjectMapper();

    private ObjectNode actionsRun(long id, String name, String conclusion) {
        ObjectNode run = mapper.createObjectNode().put("id", id).put("name", name).put("status", "completed")
                .put("conclusion", conclusion);
        run.putObject("app").put("id", 15368).put("slug", "github-actions");
        return run;
    }

    private ObjectNode inSuite(ObjectNode run, long suite) {
        run.putObject("check_suite").put("id", suite);
        return run;
    }

    private ObjectNode otherAppRun(long id, String name, String conclusion) {
        ObjectNode run = mapper.createObjectNode().put("id", id).put("name", name).put("status", "completed")
                .put("conclusion", conclusion);
        run.putObject("app").put("id", 77).put("slug", "TEST-ci");
        return run;
    }

    private List<Long> kept(List<JsonNode> runs) {
        return SupersededCancellations.drop(runs, WORKFLOWS).stream().map(run -> run.path("id").asLong()).toList();
    }

    @Test
    void aCancelledRunReplacedInTheSameWorkflowIsDropped() {
        List<JsonNode> runs = List.of(inSuite(actionsRun(900200, "TEST-build", "success"), NEW_SUITE),
                inSuite(actionsRun(900100, "TEST-build", "cancelled"), OLD_SUITE));
        assertEquals(List.of(900200L), kept(runs));
    }

    @Test
    void aCancelledRunIsKeptBesideTheSameNameInAnotherWorkflow() {
        List<JsonNode> runs = List.of(inSuite(actionsRun(900100, "TEST-build", "cancelled"), OLD_SUITE),
                inSuite(actionsRun(900200, "TEST-build", "success"), OTHER_WORKFLOW_SUITE));
        assertEquals(List.of(900100L, 900200L), kept(runs));
    }

    @Test
    void anOlderFailureIsKept() {
        List<JsonNode> runs = List.of(inSuite(actionsRun(900100, "TEST-build", "failure"), OLD_SUITE),
                inSuite(actionsRun(900200, "TEST-build", "success"), NEW_SUITE));
        assertEquals(List.of(900100L, 900200L), kept(runs));
    }

    @Test
    void theNewestRunCancelledIsKept() {
        List<JsonNode> runs = List.of(inSuite(actionsRun(900100, "TEST-build", "success"), OLD_SUITE),
                inSuite(actionsRun(900200, "TEST-build", "cancelled"), NEW_SUITE));
        assertEquals(List.of(900100L, 900200L), kept(runs));
    }

    @Test
    void aCancelledRunIsKeptBesideANewerRunOfAnotherName() {
        List<JsonNode> runs = List.of(inSuite(actionsRun(900100, "TEST-deploy", "cancelled"), OLD_SUITE),
                inSuite(actionsRun(900200, "TEST-lint", "success"), NEW_SUITE));
        assertEquals(List.of(900100L, 900200L), kept(runs));
    }

    @Test
    void anActionsRunOfAnUnknownWorkflowIsNeverDropped() {
        List<JsonNode> runs = List.of(inSuite(actionsRun(900100, "TEST-build", "cancelled"), 900999),
                inSuite(actionsRun(900200, "TEST-build", "success"), 900998));
        assertEquals(List.of(900100L, 900200L), kept(runs));
    }

    @Test
    void withNoWorkflowsKnownNothingIsDropped() {
        List<JsonNode> runs = List.of(inSuite(actionsRun(900200, "TEST-build", "success"), NEW_SUITE),
                inSuite(actionsRun(900100, "TEST-build", "cancelled"), OLD_SUITE));
        assertEquals(2, SupersededCancellations.drop(runs, Map.of()).size());
    }

    @Test
    void anotherAppsCancelledRunIsReplacedByItsOwnNewerRun() {
        List<JsonNode> runs = List.of(otherAppRun(900100, "TEST-build", "cancelled"),
                otherAppRun(900200, "TEST-build", "success"));
        assertEquals(List.of(900200L), kept(runs));
    }

    @Test
    void anotherAppsRunNeverReplacesAnActionsRun() {
        List<JsonNode> runs = List.of(inSuite(actionsRun(900100, "TEST-build", "cancelled"), OLD_SUITE),
                otherAppRun(900200, "TEST-build", "success"));
        assertEquals(List.of(900100L, 900200L), kept(runs));
    }

    // ---- a job that sums up the others fails when its workflow run is cancelled (artyomsv/code-spire#546) ----

    private static final WorkflowRun CANCELLED_RUN = completed(1, 900400, "cancelled");

    private static final WorkflowRun RUNNING = new WorkflowRun(2, 900400, "in_progress", "");

    private List<JsonNode> read(Map<Long, WorkflowRun> workflows, ObjectNode... runs) {
        return SupersededCancellations.drop(List.of(runs), workflows);
    }

    private ObjectNode failedSum() {
        return inSuite(actionsRun(900100, "TEST-sum", "failure"), OLD_SUITE);
    }

    @Test
    void aFailureInACancelledWorkflowRunIsDroppedOnceItsNewerRunExists() {
        List<JsonNode> read = read(Map.of(OLD_SUITE, CANCELLED_RUN, NEW_SUITE, completed(2, 900400, "success")),
                failedSum(), inSuite(actionsRun(900200, "TEST-sum", "success"), NEW_SUITE));

        assertEquals(List.of(900200L), read.stream().map(run -> run.path("id").asLong()).toList());
    }

    @Test
    void aFailureInACancelledWorkflowRunStillRunsUntilItsNewerRunExists() {
        ObjectNode failed = failedSum();

        JsonNode read = read(Map.of(OLD_SUITE, CANCELLED_RUN, NEW_SUITE, RUNNING), failed).getFirst();

        assertEquals("in_progress", read.path("status").asText());
        assertTrue(read.path("conclusion").isMissingNode());
        assertEquals("failure", failed.path("conclusion").asText(), "the run that was read is not changed");
    }

    @Test
    void aFailureIsKeptWhenTheNewerWorkflowRunEndedWithoutItsCheck() {
        assertEquals(List.of(failedSum()), read(Map.of(OLD_SUITE, CANCELLED_RUN,
                NEW_SUITE, completed(2, 900400, "success")), failedSum()));
    }

    @Test
    void aFailureIsKeptWhenNothingNewerRuns() {
        assertEquals(List.of(failedSum()), read(Map.of(OLD_SUITE, CANCELLED_RUN), failedSum()));
        assertEquals(List.of(failedSum()), read(Map.of(OLD_SUITE, completed(3, 900400, "cancelled"),
                NEW_SUITE, RUNNING), failedSum()), "an older workflow run replaces nothing");
        assertEquals(List.of(failedSum()), read(Map.of(OLD_SUITE, CANCELLED_RUN,
                NEW_SUITE, new WorkflowRun(2, 900401, "in_progress", "")), failedSum()), "another workflow");
    }

    @Test
    void aFailureInAWorkflowRunNobodyCancelledStaysWhileANewerOneRuns() {
        assertEquals(List.of(failedSum()), read(Map.of(OLD_SUITE, completed(1, 900400, "failure"),
                NEW_SUITE, RUNNING), failedSum()));
    }

    @Test
    void aPassedJobOfACancelledWorkflowRunStaysPassed() {
        ObjectNode passed = inSuite(actionsRun(900100, "TEST-lint", "success"), OLD_SUITE);

        assertEquals(List.of(passed), read(Map.of(OLD_SUITE, CANCELLED_RUN, NEW_SUITE, RUNNING), passed));
    }

    @Test
    void anyCancelledSaysWhetherTheWorkflowReadIsNeeded() {
        assertTrue(SupersededCancellations.anyCancelled(List.of(actionsRun(900100, "TEST-build", "cancelled"))));
        assertFalse(SupersededCancellations.anyCancelled(List.of(actionsRun(900100, "TEST-build", "failure"))));
    }
}
