package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static dev.codespire.contract.event.RunWorkStoreUnavailable.PUBLISHER_IMAGE_PULL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A Docker publisher image may be missing even when every build in the store is readable. */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkPublisherImagePullIT extends WorkBuildStoreCase {
    private UUID shared;
    private RunCommand.ExecuteWorkRun build;
    private UUID attempt;
    private RunWorkStoreUnavailable pull;

    @BeforeEach
    void publishingFromTheStore() throws Exception {
        shared = select("a");
        build = dispatch(55);
        attempt = deliverable(build, shared);
        delivery.drain();
        pull = new RunWorkStoreUnavailable(build.runId(), attempt, permits.getLast().permit().issuedAt(),
                PUBLISHER_IMAGE_PULL);
        asked.clear();
    }

    @Test
    void onlyTheDeliveryWaitsOneMinuteAndAnOldReportCannotWithdrawTheRenewal() throws Exception {
        long earliest = oneMinuteFromNow();
        saga.on(pull);
        long due = dueTime();
        assertTrue(earliest <= due && due <= oneMinuteFromNow());
        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'publisher_not_ready'"));
        shownOnItem(build, "publisher_not_ready");
        assertTrue(bell().isEmpty());
        assertEquals("awaiting_delivery", runs.find(build.runId()).orElseThrow().status());

        saga.on(pull);
        assertEquals(due, dueTime(), "a duplicate must not extend the wait");
        delivery.drain();
        assertEquals(1, permits.size());
        aMinuteLater();

        assertEquals(2, permits.size());
        assertFreshPermit();
        saga.on(pull);
        assertEquals(1, effects(attempt, "state = 'publishing' AND reason = 'publisher_not_ready'"));
        assertTrue(asked.isEmpty());
        assertTrue(silent.isEmpty());
        assertTrue(bell().isEmpty());
        assertTrue(cancelled.isEmpty());
    }

    private void assertFreshPermit() {
        WorkPublicationPermit fresh = permits.getLast().permit();
        assertEquals(build.runId(), permits.getLast().runId());
        assertEquals(attempt, fresh.deliveryAttemptId());
        assertEquals(HEAD, fresh.head());
        assertTrue(fresh.issuedAt().isAfter(pull.permitIssuedAt()));
    }

    /** Use the database's clock for both bounds, with the same precision as not_before. */
    private long oneMinuteFromNow() throws Exception {
        return count("SELECT (extract(epoch FROM now() + INTERVAL '1 minute') * 1000000)::bigint");
    }

    private long dueTime() throws Exception {
        return count("SELECT (extract(epoch FROM not_before) * 1000000)::bigint FROM work_delivery_effect"
                + " WHERE attempt_id = ?", attempt);
    }

    private void aMinuteLater() throws Exception {
        execute("UPDATE work_delivery_effect SET not_before = not_before - INTERVAL '1 minute' WHERE attempt_id = ?", attempt);
        delivery.drain();
    }

    /** A retry actually consults store health, whereas another delivery's first permit goes out even during an outage. */
    @Test
    void anotherItemCanStartFromItsStoredBuildDuringThePull() throws Exception {
        RunCommand.ExecuteWorkRun other = dispatch(56);
        ready(other, HeldIn.store(shared));
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
        WorkGate gate = store.load(itemOf(other)).gate();

        saga.on(pull);
        assertTrue(silent.isEmpty());
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-retry", true, "TEST answer",
                "TEST-delivery-admin").status());
        dispatcher.drain();

        RunCommand.ExecuteWorkRun retry = heldCommands.getLast();
        assertEquals(other.runId(), retry.execution().startFromRunId());
        assertEquals(shared, retry.startStore().id());
        assertTrue(asked.contains(other.runId()));
        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'publisher_not_ready'"));
    }

    @Test
    void everyPartOfThePermitIdentityMustMatch() throws Exception {
        saga.on(new RunWorkStoreUnavailable("TEST-other", attempt, pull.permitIssuedAt(), PUBLISHER_IMAGE_PULL));
        saga.on(new RunWorkStoreUnavailable(build.runId(), UUID.randomUUID(), pull.permitIssuedAt(), PUBLISHER_IMAGE_PULL));
        saga.on(new RunWorkStoreUnavailable(build.runId(), attempt, pull.permitIssuedAt().plusNanos(1), PUBLISHER_IMAGE_PULL));

        assertEquals(1, effects(attempt, "state = 'publishing' AND reason IS NULL AND not_before IS NULL"));
        assertTrue(silent.isEmpty());
        assertTrue(asked.isEmpty());
    }

    @Test
    void aReportAfterCompletionCannotReopenDelivery() throws Exception {
        forge.stubFor(post(urlPathEqualTo("/repos/" + scope + "/pulls")).willReturn(okJson("""
                {"number":901,"html_url":"https://forge.example.invalid/TEST-pull/901","draft":false}
                """)));
        saga.on(new RunResult.RunFinished(build.runId(), "refs/heads/" + build.execution().branch(),
                List.of("TEST-result"), List.of(), Map.of("INPUT", 7L), false, List.of()));
        delivery.advance(attempt);
        assertEquals(1, effects(attempt, "state = 'delivered'"));

        saga.on(pull);
        delivery.drain();

        assertEquals(1, effects(attempt, "state = 'delivered'"));
        assertEquals(1, permits.size());
        assertTrue(silent.isEmpty());
    }

    @Test
    void aRepeatedTerminalFailureStopsDeliveryAndReleasesTheBuildOnce() throws Exception {
        String charges = "SELECT count(*) FROM llm_charge WHERE subject_kind='RUN' AND subject_id=?";
        long paid = count(charges, build.runId());
        assertTrue(paid > 0);
        saga.on(pull);
        aMinuteLater();
        String detail = "The publication host could not pull the publisher image (PULL_FAILED). "
                + "Check image availability and registry access on the publication host.";
        RunResult.RunFailed failure = new RunResult.RunFailed(build.runId(), "PUBLISHER_FAILED", detail, true,
                Map.of("INPUT", 7L), List.of()).withFacts(RunFailureFacts.NONE.withPushed(false));

        saga.on(failure);
        delivery.advance(attempt);
        saga.on(failure);
        saga.on(pull);
        delivery.drain();

        FactoryRunProjection.RunView run = runs.find(build.runId()).orElseThrow();
        assertEquals("failed", run.status());
        assertEquals("WORKER_FAILED", run.failureCause());
        assertEquals(detail, run.failureDetail());
        assertEquals(Boolean.FALSE, run.failure().pushed());
        assertEquals(1, effects(attempt, "state = 'refused' AND reason = 'publication_failed'"));
        assertEquals("stopped", store.load(itemOf(build)).workflowStatus());
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", build.runId()));
        assertEquals(paid, count(charges, build.runId()));
        assertEquals(2, permits.size());
        assertTrue(silent.isEmpty());
        assertTrue(asked.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"absent", "null"})
    void legacyOutagesWarnAndProbeUntilRecovery(String cause) throws Exception {
        ObjectNode message = mapper.valueToTree(pull);
        if ("absent".equals(cause)) {
            message.remove("cause");
        } else {
            message.putNull("cause");
        }
        saga.on(mapper.treeToValue(message, RunResult.class));

        assertEquals(Set.of(shared), silent);
        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'build_store_unavailable'"));
        assertEquals(shared.toString(), bell().getFirst().subject());
        aMinuteLater();
        assertEquals(List.of(build.runId()), asked);
        assertEquals(1, permits.size());

        silent.clear();
        aMinuteLater();
        assertEquals(List.of(build.runId(), build.runId()), asked);
        assertEquals(2, permits.size());
        assertEquals(attempt, permits.getLast().permit().deliveryAttemptId());
        assertEquals(1, effects(attempt, "state = 'publishing'"));
    }
}
