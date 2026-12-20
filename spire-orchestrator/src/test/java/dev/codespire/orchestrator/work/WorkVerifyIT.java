package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.ResolveGate;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The verify phase end to end in the orchestrator (M4): claim, send, result, gate, retry. Only the buses are TEST boundaries. */
@QuarkusTest
@TestSecurity(user = "TEST-verify-admin", roles = "spire-admin")
class WorkVerifyIT extends WorkPreparedFixture {
    @Inject RunResultSaga saga;
    @Inject WorkItemControl control;
    @Inject WorkVerifyDeadline deadline;

    /** A prepared item whose build reached its checkpoint, so verify has started. */
    String built(String profile, int number) throws Exception {
        String id = admit(profile, number);
        register(id);
        if ("assisted".equals(profile)) {
            var gate = store.load(id).gate();
            transitions.answer(gate.id(), gate.version(), "TEST-approve-plan", true, "TEST plan", "TEST-verify-admin");
        }
        checkpoint();
        assertEquals("verify", store.load(id).phase());
        assertEquals("active", store.load(id).workflowStatus());
        return id;
    }

    void checkpoint() {
        dispatcher.drain();
        var command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9));
    }

    void failedVerify() {
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
    }

    String string(String sql, String value) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, value);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        }
    }

    byte[] bytes(String sql, String value) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, value);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getBytes(1) : null; }
        }
    }

    /** The tracker answers this issue with these labels, or with an outage when labels is null. */
    void trackerAnswers(int number, String label) {
        String endpoint = "/repos/" + scope + "/issues/" + number;
        if (label == null) {
            forge.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo(endpoint))
                    .willReturn(com.github.tomakehurst.wiremock.client.WireMock.aResponse().withStatus(503)));
            return;
        }
        var ticket = mapper.createObjectNode().put("id", 50000 + number).put("number", number).put("repository_url", forge.baseUrl() + "/repos/" + scope)
                .put("html_url", forge.baseUrl() + "/" + scope + "/issues/" + number).put("title", "TEST-prepared-task").put("body", "TEST-identical task").put("state", "open");
        var labels = ticket.putArray("labels");
        if (!label.isEmpty()) labels.add(label);
        forge.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo(endpoint))
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.okJson(ticket.toString())));
    }

    /** Review of PR #184 (C1): a failed result for an item no longer selected ends it, and wedges nothing. */
    @Test void aFailedResultAfterTheLabelIsRemovedEndsTheItemNotEligible() throws Exception {
        String id = built("autonomous", 80);
        trackerAnswers(80, "");
        failedVerify();
        var item = store.load(id);
        assertEquals("not_eligible", item.workflowStatus());
        assertFalse(item.progress().reserved());
        assertEquals("applied", string("SELECT state FROM work_verify_effect WHERE work_item_id=?", id));
    }

    /** A tracker outage is not a decision: the result waits, stored, and the sweep applies it once the tracker answers. */
    @Test void aFailedResultDuringATrackerOutageIsAppliedOnceTheTrackerAnswers() throws Exception {
        String id = built("autonomous", 81);
        trackerAnswers(81, null);
        failedVerify();
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals("reported", string("SELECT state FROM work_verify_effect WHERE work_item_id=?", id));
        trackerAnswers(81, "TEST-autonomous");
        verifyResults.recover();
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        assertEquals("verify_failed", store.load(id).reason());
    }

    /** One result the sweep cannot read must not starve the newer ones behind it. */
    @Test void anUnreadableStoredResultDoesNotStarveTheSweep() throws Exception {
        String first = built("autonomous", 82);
        trackerAnswers(82, null);
        failedVerify();
        String second = built("autonomous", 83);
        trackerAnswers(83, null);
        failedVerify();
        executeWith("UPDATE work_verify_effect SET result=? WHERE work_item_id=?", new byte[]{0}, first);
        trackerAnswers(83, "TEST-autonomous");
        verifyResults.recover();
        assertEquals("verify_failed", store.load(second).reason());
        assertEquals("reported", string("SELECT state FROM work_verify_effect WHERE work_item_id=?", first));
    }

    /** Review of PR #184 (I1): a verify that never answers is given up past its limit, and a person decides. */
    @Test void aSilentVerifyIsReportedUnverifiedPastItsLimit() throws Exception {
        String id = built("autonomous", 84);
        verifier.drain();
        assertEquals("sent", string("SELECT state FROM work_verify_effect WHERE work_item_id=?", id));

        assertEquals(0, deadline.expire(java.time.Instant.now()), "within its limit a verify is left alone");
        assertEquals("active", store.load(id).workflowStatus());

        assertEquals(1, deadline.expire(java.time.Instant.now().plus(java.time.Duration.ofHours(2))));
        var item = store.load(id);
        assertEquals("waiting_approval", item.workflowStatus());
        assertEquals("verify_unverified", item.reason());
        assertEquals("verify_could_not_run", item.progress().execution().verification().reason());
    }

    /** Review of PR #184 (M-1): a late, different result for an attempt never overrides the one already stored. */
    @Test void aLateResultCannotOverrideTheStoredOne() throws Exception {
        String id = built("autonomous", 85);
        trackerAnswers(85, null);
        failedVerify();
        assertEquals("reported", string("SELECT state FROM work_verify_effect WHERE work_item_id=?", id));
        trackerAnswers(85, "TEST-autonomous");

        verifyResults.apply(passed(verifies.getLast()));

        var item = store.load(id);
        assertEquals("verify", item.phase(), "the stored FAILED decides, not the late PASSED");
        assertEquals("verify_failed", item.reason());
    }

    /** Review of PR #184 (M-2): a verify is given only the time the item has left, as a build is. */
    @Test void verifyIsGivenOnlyTheItemsRemainingTime() throws Exception {
        String id = admit("autonomous", 86);
        register(id);
        dispatcher.drain();
        var build = heldCommands.getLast();
        long cap = store.load(id).policy().limits().maxWallClockSeconds();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), cap - 20));
        assertEquals("verify", store.load(id).phase());
        long left = cap - store.load(id).progress().wallSeconds();
        assertTrue(left > 0 && left < 60, "the fixture must leave less than the 60 second verify limit, left " + left);

        verifier.drain();

        assertEquals(left, verifies.getLast().timeoutSeconds());
    }

    @Test void startingVerifySendsTheBoundChecksOnce() throws Exception {
        String id = built("autonomous", 61);
        verifier.drain();
        verifier.drain();
        assertEquals(1, verifies.size());
        var command = verifies.getFirst();
        assertEquals(store.load(id).progress().execution().head(), command.head());
        assertEquals(CHECKS, command.commands());
        assertEquals(60, command.timeoutSeconds());
        assertEquals("sent", string("SELECT state FROM work_verify_effect WHERE work_item_id=?", id));
    }

    @Test void passedCompletesVerifyAndDeliveryMayStart() throws Exception {
        String id = built("autonomous", 62);
        verifyPassed(id);
        assertTrue(store.load(id).progress().execution().verification().passed());
        assertEquals("applied", string("SELECT state FROM work_verify_effect WHERE work_item_id=?", id));
    }

    @Test void verifyTimeCountsTowardTheItemsWallClock() throws Exception {
        String id = built("autonomous", 79);
        verifier.drain();
        var command = verifies.getLast();
        long before = store.load(id).progress().wallSeconds();
        verifyResults.apply(new dev.codespire.contract.event.RunVerification.RunWorkVerified(command.runId(), command.work(),
                new dev.codespire.contract.work.WorkVerification(command.attemptId(), command.head(), dev.codespire.contract.work.WorkVerification.Outcome.FAILED,
                        "check_failed", List.of(new dev.codespire.contract.work.WorkVerification.CheckResult(command.commands().getFirst(), 1, 4500, "")))));
        assertEquals(before + 5, store.load(id).progress().wallSeconds());
    }

    @Test void failedOpensAResultGateEvenInAutonomous() throws Exception {
        String id = built("autonomous", 63);
        failedVerify();
        var item = store.load(id);
        assertEquals("waiting_approval", item.workflowStatus());
        assertEquals("verify_failed", item.reason());
        assertEquals("verify", item.gate().phase());
        assertEquals("OPEN", item.gate().state());
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    @Test void unverifiedOpensAResultGateWithItsOwnReason() throws Exception {
        String id = built("autonomous", 64);
        verifier.drain();
        verifyResults.apply(unverified(verifies.getLast(), "tool_missing"));
        assertEquals("verify_unverified", store.load(id).reason());
        assertEquals("UNVERIFIED", string("SELECT outcome FROM work_verify_effect WHERE work_item_id=?", id));
    }

    @Test void retryBuildRewindsToBuildAndCountsARun() throws Exception {
        String id = built("autonomous", 65);
        failedVerify();
        var gate = store.load(id).gate();
        long runs = store.load(id).progress().runs();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-retry", true, "TEST retry", "TEST-verify-admin").status());
        var item = store.load(id);
        assertEquals("build", item.phase());
        assertEquals("active", item.workflowStatus());
        assertEquals(runs + 1, item.progress().runs());
        assertNull(item.progress().execution(), "a new build starts with no evidence of the old one");
    }

    @Test void retryStopsAtTheRunLimit() throws Exception {
        String id = built("autonomous", 66);
        for (int attempt = 0; attempt < 10 && !"stopped".equals(store.load(id).workflowStatus()); attempt++) {
            failedVerify();
            var gate = store.load(id).gate();
            transitions.answer(gate.id(), gate.version(), "TEST-retry-" + attempt, true, null, "TEST-verify-admin");
            if ("active".equals(store.load(id).workflowStatus())) checkpoint();
        }
        assertEquals("policy_cap_reached", store.load(id).reason());
        assertEquals(5, store.load(id).progress().runs());
    }

    @Test void stopNamesTheOperatorsDecision() throws Exception {
        String id = built("autonomous", 67);
        verifier.drain();
        verifyResults.apply(unverified(verifies.getLast(), "tool_missing"));
        var gate = store.load(id).gate();
        transitions.answer(gate.id(), gate.version(), "TEST-stop", false, null, "TEST-verify-admin");
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("verify_stopped_by_operator", store.load(id).reason());
    }

    @Test void aPullRequestReviewCannotAnswerAVerifyGate() throws Exception {
        String id = built("autonomous", 68);
        failedVerify();
        var gate = store.load(id).gate();
        var outcome = transitions.answer(new ResolveGate(gate.id(), gate.version(), "TEST-pr-review", true, null, "TEST-reviewer",
                ResolveGate.Channel.PR_REVIEW, gate.generation(), gate.artifact()));
        assertEquals(409, outcome.status());
        assertEquals("pr_review_requires_land_gate", outcome.reason());
        assertEquals("verify", store.load(id).phase());
    }

    @Test void aResultForASuspendedItemOpensNoGate() throws Exception {
        String id = built("autonomous", 69);
        verifier.drain();
        control.suspend(id, "scm", "TEST-takeover-during-verify", "900123", store.load(id).progress().execution().head());
        assertDoesNotThrow(() -> verifyResults.apply(failed(verifies.getLast())));
        var item = store.load(id);
        assertEquals("suspended", item.workflowStatus());
        assertTrue(item.gate() == null || !"OPEN".equals(item.gate().state()), "a suspended item gets no result gate");
        assertEquals("applied", string("SELECT state FROM work_verify_effect WHERE work_item_id=?", id));
    }

    @Test void aDuplicateResultIsAppliedOnce() throws Exception {
        String id = built("autonomous", 70);
        verifier.drain();
        var result = passed(verifies.getLast());
        verifyResults.apply(result);
        long revision = store.history(id).size();
        verifyResults.apply(result);
        assertEquals("deliver", store.load(id).phase());
        assertEquals(revision, store.history(id).size());
    }

    @Test void aResultForAnotherHeadIsRefused() throws Exception {
        String id = built("autonomous", 77);
        verifier.drain();
        var command = verifies.getLast();
        var other = new RunCommand.VerifyWork(command.runId(), command.work(), command.attemptId(), "c".repeat(40), command.commands(), command.timeoutSeconds());
        verifyResults.apply(passed(other));
        assertEquals("verify", store.load(id).phase());
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals("sent", string("SELECT state FROM work_verify_effect WHERE work_item_id=?", id));
    }

    @Test void aPassOfOtherChecksThanTheBoundOnesIsRefused() throws Exception {
        String id = built("autonomous", 78);
        verifier.drain();
        var command = verifies.getLast();
        var otherChecks = new RunCommand.VerifyWork(command.runId(), command.work(), command.attemptId(), command.head(), List.of("TEST-other-check"), 60);
        verifyResults.apply(passed(otherChecks));
        assertEquals("verify", store.load(id).phase());
        assertEquals("phase_evidence_mismatch", string("SELECT reason FROM work_verify_effect WHERE work_item_id=?", id));
    }

    @Test void theTailIsStoredEncrypted() throws Exception {
        String id = built("autonomous", 73);
        failedVerify();
        assertFalse(new String(bytes("SELECT result FROM work_verify_effect WHERE work_item_id=?", id), StandardCharsets.ISO_8859_1).contains("TEST-tail"));
    }
    @Test void aRetryStartsFromTheFailedCheckpointWithTheFailureInItsPrompt() throws Exception {
        String id = built("autonomous", 74);
        failedVerify();
        var first = verifies.getLast();
        var gate = store.load(id).gate();
        transitions.answer(gate.id(), gate.version(), "TEST-retry", true, null, "TEST-verify-admin");
        dispatcher.drain();
        var retry = heldCommands.getLast().execution();
        assertEquals(first.runId(), retry.startFromRunId());
        assertEquals(first.head(), retry.startFromHead());
        assertTrue(retry.prompt().contains("TEST-check"), retry.prompt());
        assertTrue(retry.prompt().contains("TEST-tail"), retry.prompt());
    }

    @Test void aRetryAfterAMissingCheckpointStartsFromTheBase() throws Exception {
        String id = built("autonomous", 75);
        verifier.drain();
        verifyResults.apply(unverified(verifies.getLast(), "checkpoint_missing"));
        var gate = store.load(id).gate();
        transitions.answer(gate.id(), gate.version(), "TEST-retry", true, null, "TEST-verify-admin");
        dispatcher.drain();
        var retry = heldCommands.getLast().execution();
        assertNull(retry.startFromRunId());
        assertTrue(retry.prompt().contains("could not be read"), retry.prompt());
    }

    void unverifiedVerify(String reason) {
        verifier.drain();
        verifyResults.apply(unverified(verifies.getLast(), reason));
    }

    static final String ACCEPT_NOTE = "TEST-this repository declares no checks";

    WorkItemTransitions.Outcome accept(String id) {
        var gate = store.load(id).gate();
        return transitions.acceptUnverified(new WorkItemTransitions.AcceptUnverified(gate.id(), gate.version(), "TEST-accept-" + gate.id(),
                ACCEPT_NOTE, "TEST-verify-admin"));
    }

    /** artyomsv/code-spire#615: a build setup with no check commands could only be retried or stopped. */
    @Test void acceptingAnUnverifiedResultDeliversTheBuildAsItIs() throws Exception {
        String id = built("autonomous", 87);
        unverifiedVerify("no_checks_declared");
        long runs = store.load(id).progress().runs(), steps = store.load(id).progress().steps();

        var outcome = accept(id);

        assertEquals(200, outcome.status(), outcome.reason());
        var item = store.load(id);
        assertEquals("deliver", item.phase());
        assertEquals("active", item.workflowStatus());
        assertEquals(runs, item.progress().runs(), "accepting spends no build");
        assertEquals(steps + 1, item.progress().steps(), "the accepted build completes its step, as a passed one does");
        assertEquals(dev.codespire.contract.work.WorkVerification.Outcome.UNVERIFIED, item.progress().execution().verification().outcome(),
                "an acceptance never turns the result into a pass");
        assertEquals("TEST-verify-admin", item.progress().execution().acceptance().resolver());
        assertEquals(ACCEPT_NOTE, item.progress().execution().acceptance().note());
        assertEquals("APPROVED", string("SELECT state FROM work_item_gate WHERE work_item_id=? AND phase='verify'", id));
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    @Test void theJourneyNamesWhoAcceptedAndWhy() throws Exception {
        String id = built("autonomous", 88);
        unverifiedVerify("tool_missing");
        accept(id);

        var journey = WorkItemMilestones.of(store.history(id));
        var accepted = journey.stream().filter(entry -> "VERIFY_ACCEPTED".equals(entry.type())).toList();
        assertEquals(1, accepted.size());
        assertEquals("verify_accepted_unverified", accepted.getFirst().reason());
        assertEquals("TEST-verify-admin", accepted.getFirst().resolver());
        assertEquals(ACCEPT_NOTE, accepted.getFirst().note());
        assertEquals(1, journey.stream().filter(entry -> entry.note() != null).count(), "later facts carry the resolved gate along, not its note");
    }

    @Test void aFailedCheckCannotBeAccepted() throws Exception {
        String id = built("autonomous", 89);
        failedVerify();

        var outcome = accept(id);

        assertEquals(409, outcome.status());
        assertEquals("accept_requires_unverified_result", outcome.reason());
        var item = store.load(id);
        assertEquals("verify_failed", item.reason());
        assertEquals("OPEN", item.gate().state(), "the refused answer leaves Retry build and Stop");
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    @Test void aMissingCheckpointCannotBeAccepted() throws Exception {
        String id = built("autonomous", 90);
        unverifiedVerify("checkpoint_missing");

        var outcome = accept(id);

        assertEquals(409, outcome.status());
        assertEquals("unverified_result_not_acceptable", outcome.reason());
        assertEquals("OPEN", store.load(id).gate().state());
        assertEquals("verify", store.load(id).phase());
    }

    @Test void aRepeatedAcceptanceIsAppliedOnce() throws Exception {
        String id = built("autonomous", 91);
        unverifiedVerify("no_checks_declared");
        var gate = store.load(id).gate();
        var acceptance = new WorkItemTransitions.AcceptUnverified(gate.id(), gate.version(), "TEST-accept-once", ACCEPT_NOTE, "TEST-verify-admin");
        assertEquals(200, transitions.acceptUnverified(acceptance).status());
        long revision = store.history(id).size();

        var again = transitions.acceptUnverified(acceptance);

        assertEquals(200, again.status());
        assertEquals("answer_already_applied", again.reason());
        assertEquals(revision, store.history(id).size());
    }

    @Test void theApiAcceptsOnlyWithANote() throws Exception {
        String id = built("autonomous", 92);
        unverifiedVerify("no_checks_declared");
        var gate = store.load(id).gate();
        String path = "/api/approvals/" + gate.id() + "/accept-unverified";

        io.restassured.RestAssured.given().contentType("application/json").body(new WorkGateResource.Acceptance(gate.version(), "TEST-no-note", " "))
                .post(path).then().statusCode(400);
        io.restassured.RestAssured.given().contentType("application/json")
                .body(new WorkGateResource.Acceptance(gate.version(), "TEST-long-note", "n".repeat(dev.codespire.contract.work.WorkAcceptance.MAX_NOTE_CHARS + 1)))
                .post(path).then().statusCode(400);
        assertEquals("OPEN", store.load(id).gate().state());

        io.restassured.RestAssured.given().contentType("application/json").body(new WorkGateResource.Acceptance(gate.version(), "TEST-with-note", ACCEPT_NOTE))
                .post(path).then().statusCode(200);
        assertEquals("deliver", store.load(id).phase());
        assertEquals(ACCEPT_NOTE, store.load(id).progress().execution().acceptance().note());
    }

    @Test void aFirstBuildHasNoRetrySection() throws Exception {
        built("autonomous", 76);
        var first = heldCommands.getLast().execution();
        assertNull(first.startFromRunId());
        assertFalse(first.prompt().contains("did not pass verification"));
    }
}
