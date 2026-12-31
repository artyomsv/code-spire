package dev.codespire.runworker;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.kafka.ControlClock;
import dev.codespire.kafka.FetchMonitor;
import dev.codespire.kafka.FetchRecovery;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import io.smallrye.reactive.messaging.kafka.KafkaClientService;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.health.Liveness;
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
            overrides.put("mp.messaging.incoming." + CONTROL_LANE + ".interceptor.classes", ControlClock.class.getName());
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
        assertTrue(clients.getConsumerChannels().containsAll(Set.of(BUILD_LANE, REVIEW_LANE, CONTROL_LANE,
                RunAckBudget.SIGN_IN_CHANNEL, "build-stores-in", "harness-image-commands-in")));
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

    @Inject
    KafkaClientService clients;

    @Inject
    @Liveness
    FetchMonitor.Observer observer;

    @Inject
    RunChannels channels;

    private void aCancelStillEndsOne() throws Exception {
        assertTrue(channels.hasLeft(BUILD_LANE));
        assertTrue(channels.hasLeft(REVIEW_LANE));
        assertTrue(channels.hasLeft(RunAckBudget.SIGN_IN_CHANNEL));
        assertFalse(channels.hasLeft(CONTROL_LANE));
        endpoints(true);

        // Stop between polls, so the cancel is readable on the broker but has not reached SmallRye.
        var held = new CompletableFuture<ControlClock>();
        var sent = new CompletableFuture<Void>();
        var resume = new CompletableFuture<Void>();
        var sampling = clients.getConsumer(CONTROL_LANE).runOnPollingThread(client -> {
            var tracker = observer.forReader(CONTROL_LANE, client);
            assertTrue(tracker instanceof ControlClock);
            assertFalse(client.assignment().isEmpty());
            held.complete((ControlClock) tracker);
            sent.orTimeout(40, TimeUnit.SECONDS).join();
            var recovery = new FetchRecovery();
            recovery.sample(client, System.nanoTime(), () -> channels.hasLeft(CONTROL_LANE), tracker);
            resume.orTimeout(45, TimeUnit.SECONDS).join();
        }).subscribeAsCompletionStage();
        try {
            var clock = held.get(15, TimeUnit.SECONDS);
            send(CONTROL_LANE, new RunCommand.CancelRun(fix.runId(), "TEST cancel"));
            sent.complete(null);
            clock.advanceAfterConfirmation();
            endpoints(false);
            assertTrue(arm.working.contains(fix.runId()));
        } finally {
            sent.complete(null);
            resume.complete(null);
            sampling.toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
        await(() -> !arm.working.contains(fix.runId()));
        endpoints(true);
        assertEquals(0, membersOf(BUILD_LANE));
        assertEquals(0, membersOf(REVIEW_LANE));
    }

    private void endpoints(boolean healthy) {
        for (String path : List.of("/q/health/live", "/q/health")) {
            var response = given().get(path).then().statusCode(healthy ? 200 : 503)
                    .body("status", equalTo(healthy ? "UP" : "DOWN"))
                    .body("checks.find { it.name == 'Kafka unread backlog' }.status", equalTo(healthy ? "UP" : "DOWN"));
            if (!healthy) {
                response.body(containsString("run-control-in/0/elapsedSeconds"));
            }
        }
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
