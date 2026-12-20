package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkAcceptance;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.RestAssured;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Accept unverified in the orchestrator (artyomsv/code-spire#615, ADR-046 amended 2026-12-20): an administrator lets
 * a build whose checks did not run go on, and the pull request says so. Only the buses and the forge are TEST boundaries.
 */
@QuarkusTest
@TestSecurity(user = "TEST-accept-admin", roles = "spire-admin")
class WorkVerifyAcceptIT extends WorkPreparedFixture {
    static final String NOTE = "TEST-this repository declares no checks";

    @Inject RunResultSaga saga;
    @Inject WorkVerifyAcceptances acceptances;
    @Inject WorkDelivery delivery;
    @Inject FactoryRunProjection runs;

    @BeforeEach
    void publicationIsAccepted() {
        QuarkusMock.installMockForType(new WorkPublicationTransport() {
            @Override public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command) { return new RunLaunch.Dispatched(); }
            @Override public void cancel(String id) { }
        }, WorkPublicationTransport.class);
    }

    /** A prepared item whose build reached its checkpoint, and whose verify answered {@code reason} without running a check. */
    String unverified(int number, String reason) throws Exception {
        String id = built(number);
        verifier.drain();
        verifyResults.apply(unverified(verifies.getLast(), reason));
        return id;
    }

    String built(int number) throws Exception {
        String id = admit("autonomous", number);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        assertEquals("verify", store.load(id).phase());
        return id;
    }

    WorkItemTransitions.Outcome accept(String id) {
        WorkGate gate = store.load(id).gate();
        return acceptances.acceptUnverified(new WorkVerifyAcceptances.AcceptUnverified(gate.id(), gate.version(), "TEST-accept-" + gate.id(),
                NOTE, "TEST-accept-admin"));
    }

    String gateState(String id) throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT state FROM work_item_gate WHERE work_item_id=? AND phase='verify'")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        }
    }

    /** artyomsv/code-spire#615: a build setup with no check commands could only be retried or stopped. */
    @Test
    void acceptingAnUnverifiedResultDeliversTheBuildAsItIs() throws Exception {
        String id = unverified(87, "no_checks_declared");
        long runs = store.load(id).progress().runs();
        long steps = store.load(id).progress().steps();

        WorkItemTransitions.Outcome outcome = accept(id);

        assertEquals(200, outcome.status(), outcome.reason());
        WorkItemEvent item = store.load(id);
        assertEquals("deliver", item.phase());
        assertEquals("active", item.workflowStatus());
        assertEquals(runs, item.progress().runs(), "accepting spends no build");
        assertEquals(steps + 1, item.progress().steps(), "the accepted build completes its step, as a passed one does");
        assertEquals(WorkVerification.Outcome.UNVERIFIED, item.progress().execution().verification().outcome(),
                "an acceptance never turns the result into a pass");
        assertEquals("TEST-accept-admin", item.progress().execution().acceptance().resolver());
        assertEquals(NOTE, item.progress().execution().acceptance().note());
        assertEquals("APPROVED", gateState(id));
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    /** Without this a reviewer of the pull request reads an accepted build as a verified one. */
    @Test
    void thePullRequestSaysTheBuildWasNotVerified() throws Exception {
        String pulls = "/repos/" + scope + "/pulls";
        forge.stubFor(get(urlPathEqualTo(pulls)).willReturn(okJson("[]")));
        forge.stubFor(post(urlPathEqualTo(pulls)).willReturn(okJson("{\"number\":902,\"html_url\":\"https://forge.example.test/TEST-pull/902\",\"draft\":false}")));
        String id = unverified(93, "no_checks_declared");
        accept(id);
        UUID attempt = store.load(id).progress().attemptId();

        delivery.advance(attempt);
        WorkExecution execution = store.load(id).progress().execution();
        FactoryRunProjection.RunView run = runs.find(execution.runId()).orElseThrow();
        saga.on(new RunResult.RunFinished(run.runId(), "refs/heads/" + run.branch(), List.of("TEST-file"), List.of(), Map.of("INPUT", 7L), false, List.of()));
        delivery.advance(attempt);

        forge.verify(1, postRequestedFor(urlPathEqualTo(pulls))
                .withRequestBody(matchingJsonPath("$.body", containing("**Not verified.**")))
                .withRequestBody(matchingJsonPath("$.body", containing("`no_checks_declared`")))
                .withRequestBody(matchingJsonPath("$.body", containing("Accepted by " + WorkPullRequestUnverified.UNNAMED)))
                .withRequestBody(matchingJsonPath("$.body", containing(NOTE))));
        WorkExecution delivered = store.load(id).progress().execution();
        assertNotNull(delivered.pullRequest());
        assertNotNull(delivered.acceptance(), "the delivered execution still says it was accepted, not verified");
    }

    @Test
    void theJourneyNamesWhoAcceptedAndWhy() throws Exception {
        String id = unverified(88, "tool_missing");
        accept(id);

        List<WorkItemResource.Milestone> journey = WorkItemMilestones.of(store.history(id));
        List<WorkItemResource.Milestone> accepted = journey.stream().filter(entry -> "VERIFY_ACCEPTED".equals(entry.type())).toList();
        assertEquals(1, accepted.size());
        assertEquals("verify_accepted_unverified", accepted.getFirst().reason());
        assertEquals("TEST-accept-admin", accepted.getFirst().resolver());
        assertEquals(NOTE, accepted.getFirst().note());
        assertEquals(1, journey.stream().filter(entry -> entry.note() != null).count(), "later facts carry the resolved gate along, not its note");
    }

    @Test
    void aFailedCheckCannotBeAccepted() throws Exception {
        String id = built(89);
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));

        WorkItemTransitions.Outcome outcome = accept(id);

        assertEquals(409, outcome.status());
        assertEquals("accept_requires_unverified_result", outcome.reason());
        WorkItemEvent item = store.load(id);
        assertEquals("verify_failed", item.reason());
        assertEquals("OPEN", item.gate().state(), "the refused answer leaves Retry build and Stop");
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    @Test
    void aMissingCheckpointCannotBeAccepted() throws Exception {
        String id = unverified(90, "checkpoint_missing");

        WorkItemTransitions.Outcome outcome = accept(id);

        assertEquals(409, outcome.status());
        assertEquals("unverified_result_not_acceptable", outcome.reason());
        assertEquals("OPEN", store.load(id).gate().state());
        assertEquals("verify", store.load(id).phase());
    }

    @Test
    void aRepeatedAcceptanceIsAppliedOnce() throws Exception {
        String id = unverified(91, "no_checks_declared");
        WorkGate gate = store.load(id).gate();
        WorkVerifyAcceptances.AcceptUnverified acceptance = new WorkVerifyAcceptances.AcceptUnverified(gate.id(), gate.version(), "TEST-accept-once",
                NOTE, "TEST-accept-admin");
        assertEquals(200, acceptances.acceptUnverified(acceptance).status());
        long revision = store.history(id).size();

        WorkItemTransitions.Outcome again = acceptances.acceptUnverified(acceptance);

        assertEquals(200, again.status());
        assertEquals("answer_already_applied", again.reason());
        assertEquals(revision, store.history(id).size());
    }

    @Test
    void theApiAcceptsOnlyWithANote() throws Exception {
        String id = unverified(92, "no_checks_declared");
        WorkGate gate = store.load(id).gate();
        String path = "/api/approvals/" + gate.id() + "/accept-unverified";

        RestAssured.given().contentType("application/json").body(new WorkGateResource.Acceptance(gate.version(), "TEST-no-note", " "))
                .post(path).then().statusCode(400);
        RestAssured.given().contentType("application/json")
                .body(new WorkGateResource.Acceptance(gate.version(), "TEST-long-note", "n".repeat(WorkAcceptance.MAX_NOTE_CHARS + 1)))
                .post(path).then().statusCode(400);
        assertEquals("OPEN", store.load(id).gate().state());

        RestAssured.given().contentType("application/json").body(new WorkGateResource.Acceptance(gate.version(), "TEST-with-note", NOTE))
                .post(path).then().statusCode(200);
        assertEquals("deliver", store.load(id).phase());
        assertEquals(NOTE, store.load(id).progress().execution().acceptance().note());
    }
}
