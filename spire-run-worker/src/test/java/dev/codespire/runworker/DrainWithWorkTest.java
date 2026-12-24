package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A drain while every kind of run works: each ends in its own time, and what comes later goes to the next worker. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(DrainWithWorkTest.Worker.class)
class DrainWithWorkTest extends DrainCase {

    private static final int SLOTS = 4;

    /** Of its own: a drained application serves no other test. */
    public static class Worker extends OneSlot {
        @Override
        public Map<String, String> getConfigOverrides() {
            Map<String, String> overrides = super.getConfigOverrides();
            overrides.put("spire.run.build-concurrency", String.valueOf(SLOTS));
            return overrides;
        }
    }

    @Inject
    WorkspaceLeases leases;

    @Inject
    RunWorkerStatusReporter status;

    private RunCommand.ExecuteWorkRun build;
    private RunCommand.VerifyWork check;
    private RunCommand.ExecuteWorkDraftRun draft;
    private RunCommand.ExecuteRun fix;
    private RunCommand.ExecuteReviewRun review;

    @Test
    void everyRunEndsInItsOwnTimeAndLaterWorkGoesToTheNextWorker() throws Exception {
        everyKindWorks();
        assertTrue(membersOf(BUILD_LANE) > 0 && membersOf(REVIEW_LANE) > 0, "guards the guard: this worker is a member");
        asksForADrain();
        assertStillDraining();
        // Asked before the next worker joins: with a second member the broker would give it a share of the work anyway.
        await(() -> membersOf(BUILD_LANE) == 0 && membersOf(REVIEW_LANE) == 0);

        assertLaterCommandsGoToTheNextWorker();
        assertTheHeartbeatGoesOn();
        aCancelStillEndsOne();
        assertStillDraining();
        for (RunCommand command : List.of(build, check, draft, review)) {
            arm.end(nameOf(command));
        }
        waitUntilDrained();

        assertEachReportedItsOwnResult();
        status.report();
        await(this::saysThatItHasNoSlotsAndNoWork);
    }

    private void everyKindWorks() throws Exception {
        build = commands.command();
        check = check();
        draft = draft();
        fix = fix();
        review = review();
        for (RunCommand command : List.of(build, check, draft, fix)) {
            send(BUILD_LANE, command);
        }
        send(REVIEW_LANE, review);
        await(() -> arm.working.size() == SLOTS + 1);
    }

    private void assertLaterCommandsGoToTheNextWorker() throws Exception {
        RunCommand.ExecuteWorkRun laterBuild = commands.command();
        RunCommand.ExecuteReviewRun laterReview = review();
        send(BUILD_LANE, laterBuild);
        send(REVIEW_LANE, laterReview);

        assertEquals(List.of(laterBuild.runId()), theNextWorkerReads(BUILD_LANE, 1));
        assertEquals(List.of(laterReview.runId()), theNextWorkerReads(REVIEW_LANE, 1));
        assertEquals(SLOTS + 1, arm.started.size(), "this worker ran a command that came in its drain");
        assertTrue(runs.find(laterBuild.runId()).isEmpty(), "this worker claimed it, so the next one would refuse it");
    }

    private void assertTheHeartbeatGoesOn() {
        Instant before = heartbeatOf(build);

        leases.heartbeat();

        assertTrue(heartbeatOf(build).isAfter(before), "another worker would take the run for abandoned");
    }

    private Instant heartbeatOf(RunCommand command) {
        return leases.find(command.runId()).orElseThrow().heartbeatAt();
    }

    private void aCancelStillEndsOne() throws Exception {
        send(CONTROL_LANE, new RunCommand.CancelRun(fix.runId(), "TEST cancel"));

        await(() -> !arm.working.contains(fix.runId()));
    }

    private void assertEachReportedItsOwnResult() throws Exception {
        for (RunCommand command : List.of(build, draft, fix, review)) {
            List<JsonNode> ended = resultsOf(command);
            assertEquals(1, ended.size(), command.getClass().getSimpleName() + ": " + ended);
            assertNotEquals(ReadOnlyRunShutdown.DETAIL, ended.getFirst().path("detail").asText());
        }
        assertEquals("RunWorkReady", resultsOf(build).getFirst().get("type").asText());
        assertEquals(1, sent("cs.run-verifications", check.runId()).size());
        assertEquals(List.of(), arm.interrupted, "a drain is no stop");
        assertFalse(registry.isStopping());
    }

    private boolean saysThatItHasNoSlotsAndNoWork() {
        List<JsonNode> said = sent("cs.run-worker-status", leases.ownerId());
        List<Integer> slots = said.stream().map(status -> status.get("buildSlots").asInt()).toList();
        assertEquals(SLOTS, slots.getFirst());
        assertTrue(said.getFirst().get("partitions").size() > 0, "it reads its partitions: " + said.getFirst());
        assertEquals(Set.of(0), Set.copyOf(slots.subList(slots.indexOf(0), slots.size())), "the slots came back in a drain");
        JsonNode last = said.getLast();
        assertTrue(said.stream().anyMatch(status -> status.get("holds").size() == SLOTS), "each kind of work was listed");
        return last.get("holds").isEmpty() && last.get("partitions").isEmpty() && !last.get("stopped").asBoolean();
    }
}
