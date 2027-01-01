package dev.codespire.contract.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Accepting an unverified result (ADR-046, amended 2026-12-20): a person may let a build go on when its checks did
 * not run, never when a check failed, and the result stays UNVERIFIED with the acceptance beside it.
 */
class WorkVerifyAcceptanceTest {
    static final String HEAD = "b".repeat(40);
    final WorkExecution built = new WorkExecution("TEST-run", new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "c".repeat(64)),
            HEAD, null, null, null, null);
    final UUID gateId = UUID.randomUUID();
    final WorkAcceptance acceptance = new WorkAcceptance(gateId, "TEST-operator", "TEST-no checks in this repository", Instant.EPOCH);

    static WorkVerification unverified(String reason) {
        return new WorkVerification(UUID.randomUUID(), HEAD, WorkVerification.Outcome.UNVERIFIED, reason, List.of());
    }

    static WorkVerification failed() {
        return new WorkVerification(UUID.randomUUID(), HEAD, WorkVerification.Outcome.FAILED, "check_failed",
                List.of(new WorkVerification.CheckResult("TEST-check", 1, 1, "")));
    }

    WorkGate gate(String state) {
        return new WorkGate(gateId, 1, state, "verify", 1, 5, 1, null, "TEST-binding", Instant.EPOCH, Instant.EPOCH.plusSeconds(60), null, null, null, null);
    }

    /** An item of {@code steps} at its verify result gate, with this execution on its progress. */
    WorkItemEvent waiting(WorkSteps steps, WorkExecution execution, String reason) {
        WorkItemEvent item = new WorkStepLifecycleTest().item("auto", "auto", steps);
        WorkProgress progress = new WorkProgress(UUID.randomUUID(), "verify", "completed", true, Instant.EPOCH, 1, 0, 0, 0, 0).withExecution(execution);
        return item.decision(item.policyRevision(), item.authority(), item.policy(), "verify", "waiting_approval", reason, "GATE_OPENED", gate("OPEN"), progress);
    }

    WorkGate resolved() {
        return gate("OPEN").resolve("APPROVED", "TEST-operator", "dashboard", "TEST-key", acceptance.note());
    }

    @Test
    void onlyAPassOrAnAcceptedUnverifiedResultIsDeliverable() {
        WorkVerification passed = new WorkVerification(UUID.randomUUID(), HEAD, WorkVerification.Outcome.PASSED, null,
                List.of(new WorkVerification.CheckResult("TEST-check", 0, 1, "")));
        assertTrue(built.verified(passed).deliverable());
        assertFalse(built.deliverable(), "a build with no verify");
        assertFalse(built.verified(UUID.randomUUID()).deliverable(), "an attempt id with no outcome verified nothing");
        assertFalse(built.verified(failed()).deliverable());
        assertFalse(built.verified(unverified("no_checks_declared")).deliverable(), "unverified and not accepted");
        assertTrue(built.verified(unverified("no_checks_declared")).accepted(acceptance).deliverable());
    }

    @Test
    void anAcceptanceLeavesTheResultUnverified() {
        WorkExecution accepted = built.verified(unverified("tool_missing")).accepted(acceptance);
        assertEquals(WorkVerification.Outcome.UNVERIFIED, accepted.verification().outcome());
        assertFalse(accepted.verification().passed());
        assertEquals(acceptance, accepted.acceptance());
    }

    @Test
    void aFailedCheckAndAMissingCheckpointCannotBeAccepted() {
        assertThrows(IllegalArgumentException.class, () -> built.verified(failed()).accepted(acceptance));
        assertThrows(IllegalArgumentException.class, () -> built.verified(unverified("checkpoint_missing")).accepted(acceptance));
        assertThrows(IllegalArgumentException.class, () -> built.verified(unverified("step_run_failed")).accepted(acceptance));
        assertThrows(IllegalArgumentException.class, () -> built.accepted(acceptance), "a build with no result");
        for (String reason : List.of("no_checks_declared", "tool_missing", "timed_out", "verify_could_not_run", "runtime_quota_full",
                "check_image_unavailable"))
            assertEquals(acceptance, built.verified(unverified(reason)).accepted(acceptance).acceptance(), reason);
    }

    @Test
    void theAcceptanceFollowsTheExecutionUntilANewVerification() {
        WorkExecution accepted = built.verified(unverified("no_checks_declared")).accepted(acceptance);
        dev.codespire.contract.scm.PullRequestRef pullRequest = new dev.codespire.contract.scm.PullRequestRef(7, "https://forge.example.test/TEST/7", false);
        assertEquals(acceptance, accepted.delivered(pullRequest).acceptance());
        assertEquals(acceptance, accepted.delivered(pullRequest).reviewed("TEST-review").acceptance());
        assertNull(accepted.verified(unverified("no_checks_declared")).acceptance(), "a new result was not accepted yet");
        assertNull(accepted.verified(UUID.randomUUID()).acceptance());
    }

    @Test
    void anAcceptanceNeedsAnOperatorAndANote() {
        assertThrows(IllegalArgumentException.class, () -> new WorkAcceptance(gateId, "TEST-operator", " ", Instant.EPOCH));
        assertThrows(IllegalArgumentException.class, () -> new WorkAcceptance(gateId, "TEST-operator", null, Instant.EPOCH));
        assertThrows(IllegalArgumentException.class, () -> new WorkAcceptance(gateId, " ", "TEST-note", Instant.EPOCH));
        assertThrows(IllegalArgumentException.class, () -> new WorkAcceptance(gateId, "TEST-operator", "n".repeat(WorkAcceptance.MAX_NOTE_CHARS + 1), Instant.EPOCH));
        assertEquals(WorkAcceptance.MAX_NOTE_CHARS, new WorkAcceptance(gateId, "TEST-operator", "n".repeat(WorkAcceptance.MAX_NOTE_CHARS), Instant.EPOCH).note().length());
    }

    @Test
    void onlyADashboardOperatorWithANoteAccepts() {
        assertTrue(new ResolveGate(gateId, 1, "TEST-key", true, "TEST-note", "TEST-operator", ResolveGate.Channel.DASHBOARD, 1, "TEST-binding", true).acceptUnverified());
        assertThrows(IllegalArgumentException.class, () -> new ResolveGate(gateId, 1, "TEST-key", true, "TEST-note", "TEST-actor",
                ResolveGate.Channel.TRACKER, 1, "TEST-binding", true), "a tracker command carries no note");
        assertThrows(IllegalArgumentException.class, () -> new ResolveGate(gateId, 1, "TEST-key", true, "TEST-note", "TEST-actor",
                ResolveGate.Channel.PR_REVIEW, 1, "TEST-binding", true));
        assertThrows(IllegalArgumentException.class, () -> new ResolveGate(gateId, 1, "TEST-key", true, " ", "TEST-operator",
                ResolveGate.Channel.DASHBOARD, 1, "TEST-binding", true));
        assertThrows(IllegalArgumentException.class, () -> new ResolveGate(gateId, 1, "TEST-key", false, "TEST-note", "TEST-operator",
                ResolveGate.Channel.DASHBOARD, 1, "TEST-binding", true), "an acceptance is never a Stop");
        assertFalse(new ResolveGate(gateId, 1, "TEST-key", true, null, "TEST-actor", ResolveGate.Channel.TRACKER, 1, "TEST-binding").acceptUnverified());
    }

    @Test
    void anUnverifiedGateAcceptsAndVerifyIsOver() {
        WorkItemEvent waiting = waiting(null, built.verified(unverified("no_checks_declared")), "verify_unverified");
        assertNull(WorkVerifyAcceptance.refusal(waiting));

        WorkItemEvent accepted = WorkVerifyAcceptance.accept(waiting, resolved(), acceptance);

        assertEquals("verify", accepted.phase());
        assertEquals("awaiting_input", accepted.workflowStatus());
        assertEquals(WorkVerifyAcceptance.REASON, accepted.reason());
        assertEquals(WorkVerifyAcceptance.MILESTONE, accepted.milestone());
        assertEquals("APPROVED", accepted.gate().state());
        assertFalse(accepted.progress().reserved());
        assertEquals(acceptance, accepted.progress().execution().acceptance());
        assertTrue(accepted.progress().execution().deliverable());
    }

    @Test
    void aFailedGateIsRefused() {
        WorkItemEvent waiting = waiting(null, built.verified(failed()), "verify_failed");
        assertEquals("accept_requires_unverified_result", WorkVerifyAcceptance.refusal(waiting));
        assertThrows(IllegalStateException.class, () -> WorkVerifyAcceptance.accept(waiting, resolved(), acceptance));
    }

    @Test
    void aResultThatLeavesNothingToDeliverIsRefused() {
        assertEquals("unverified_result_not_acceptable",
                WorkVerifyAcceptance.refusal(waiting(null, built.verified(unverified("checkpoint_missing")), "verify_unverified")));
        assertEquals("unverified_result_not_acceptable",
                WorkVerifyAcceptance.refusal(waiting(null, built.verified(unverified("step_run_failed")), "verify_unverified")));
    }

    @Test
    void onlyAnOpenVerifyResultGateIsAccepted() {
        WorkItemEvent waiting = waiting(null, built.verified(unverified("no_checks_declared")), "verify_unverified");
        WorkItemEvent closed = waiting.decision(waiting.policyRevision(), waiting.authority(), waiting.policy(), "verify", "waiting_approval",
                "verify_unverified", "TEST", gate("EXPIRED"), waiting.progress());
        assertEquals("accept_requires_unverified_result", WorkVerifyAcceptance.refusal(closed));
        WorkItemEvent permission = waiting.decision(waiting.policyRevision(), waiting.authority(), waiting.policy(), "verify", "waiting_approval",
                "approval_required", "TEST", gate("OPEN"), waiting.progress());
        assertEquals("accept_requires_unverified_result", WorkVerifyAcceptance.refusal(permission), "a permission gate asks about no result");
        WorkItemEvent stopped = waiting.decision(waiting.policyRevision(), waiting.authority(), waiting.policy(), "verify", "stopped",
                "verify_unverified", "TEST", gate("OPEN"), waiting.progress());
        assertEquals("accept_requires_unverified_result", WorkVerifyAcceptance.refusal(stopped));
    }

    @Test
    void anAcceptanceResolvesTheItemsOwnGate() {
        WorkItemEvent waiting = waiting(null, built.verified(unverified("no_checks_declared")), "verify_unverified");
        WorkAcceptance other = new WorkAcceptance(UUID.randomUUID(), "TEST-operator", "TEST-note", Instant.EPOCH);
        assertThrows(IllegalArgumentException.class, () -> WorkVerifyAcceptance.accept(waiting, resolved(), other));
    }

    @Test
    void anAcceptedStepCompletesAndTheNextOneBuilds() {
        WorkItemEvent waiting = waiting(WorkSteps.of(2), built.verified(unverified("no_checks_declared")), "verify_unverified");

        WorkItemEvent next = WorkStepLifecycle.next(WorkVerifyAcceptance.accept(waiting, resolved(), acceptance));

        assertEquals("build", next.phase());
        assertEquals("STEP_COMPLETED", next.milestone());
        assertEquals(1, next.steps().index());
        assertEquals(acceptance, next.steps().completed().getFirst().execution().acceptance());
    }

    @Test
    void theLastAcceptedStepIsDeliveredWithItsAcceptance() {
        WorkSteps one = WorkSteps.of(2).completedWith(WorkStepsTest.step(0, "TEST-run-0", "1".repeat(40)));
        WorkItemEvent waiting = waiting(one, built.verified(unverified("no_checks_declared")), "verify_unverified");

        WorkItemEvent next = WorkStepLifecycle.next(WorkVerifyAcceptance.accept(waiting, resolved(), acceptance));

        assertEquals("deliver", next.phase());
        assertEquals(HEAD, next.progress().execution().head());
        assertEquals(acceptance, next.progress().execution().acceptance(), "delivery must know this build was accepted, not verified");
        assertTrue(next.progress().execution().deliverable());
    }

    @Test
    void anUnacceptedUnverifiedStepNeverCompletes() {
        assertThrows(IllegalArgumentException.class, () -> new WorkSteps.StepResult(0, built.verified(unverified("no_checks_declared")), false, true));
        assertThrows(IllegalArgumentException.class, () -> new WorkSteps.StepResult(0, built.verified(failed()), false, true));
    }

    /** The hard requirement of artyomsv/code-spire#615: a gate opened before the upgrade is answered after it. */
    @Test
    void anExecutionStoredBeforeAcceptanceExistedStillReadsAndCanBeAccepted() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        ObjectNode stored = mapper.valueToTree(built.verified(unverified("no_checks_declared")));
        stored.remove("acceptance");

        WorkExecution read = mapper.treeToValue(stored, WorkExecution.class);

        assertNull(read.acceptance());
        assertFalse(read.deliverable());
        WorkItemEvent accepted = WorkVerifyAcceptance.accept(waiting(null, read, "verify_unverified"), resolved(), acceptance);
        assertTrue(accepted.progress().execution().deliverable());
        assertEquals(accepted.progress().execution(), mapper.readValue(mapper.writeValueAsBytes(accepted.progress().execution()), WorkExecution.class));
    }

    /** An item of the step fixture at verify, binding these commands, under this verify mode. */
    private WorkItemEvent verified(String mode, List<String> commands, WorkVerification result) {
        WorkItemEvent item = new WorkStepLifecycleTest().item("auto", mode, WorkSteps.of(2)).prepared(new WorkPreparation(WorkDraftTest.stored('d'),
                WorkDraftTest.stored('e'), "main", "a".repeat(40), "codex", "TEST-model", "system:draft@1", WorkPreparation.STEPS_BINDING, null, null, commands, 60))
                .stepped(WorkSteps.of(2));
        return item.decision(item.policyRevision(), item.authority(), item.policy(), "verify", "active", "phase_started", "TEST", null,
                new WorkProgress(UUID.randomUUID(), "verify", "completed", false, Instant.EPOCH, 1, 0, 0, 0, 0).withExecution(built.verified(result)));
    }

    @Test
    void onlyAnItemWithNoChecksUnderVerifyAutoIsSkipped() {
        assertTrue(WorkVerifyAcceptance.skips(verified("auto", List.of(), unverified("no_checks_declared"))));
        assertFalse(WorkVerifyAcceptance.skips(verified("approve", List.of(), unverified("no_checks_declared"))), "this mode asks a person");
        assertFalse(WorkVerifyAcceptance.skips(verified("auto", List.of("TEST-check"), unverified("no_checks_declared"))), "the item has a check");
        assertFalse(WorkVerifyAcceptance.skips(verified("auto", List.of(), unverified("verify_could_not_run"))));
        assertThrows(IllegalStateException.class,
                () -> WorkVerifyAcceptance.skip(verified("approve", List.of(), unverified("no_checks_declared")), Instant.EPOCH));
    }

    @Test
    void aSkippedStepCompletesUnverifiedWithNobodyNamed() throws Exception {
        WorkItemEvent skipped = WorkVerifyAcceptance.skip(verified("auto", List.of(), unverified("no_checks_declared")), Instant.EPOCH);

        assertEquals(WorkVerifyAcceptance.SKIPPED_MILESTONE, skipped.milestone());
        WorkExecution execution = skipped.progress().execution();
        assertTrue(execution.acceptance().byPolicy());
        assertTrue(execution.deliverable());
        assertFalse(execution.verification().passed());
        assertEquals("build", WorkStepLifecycle.next(skipped).phase());
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        assertEquals(execution, mapper.readValue(mapper.writeValueAsBytes(execution), WorkExecution.class));
    }

    @Test
    void thePolicyAcceptsNothingButNoChecks() {
        assertThrows(IllegalArgumentException.class, () -> built.verified(unverified("tool_missing")).accepted(WorkAcceptance.ofPolicy(Instant.EPOCH)));
        assertThrows(NullPointerException.class, () -> new WorkAcceptance(null, "TEST-operator", "TEST-note", Instant.EPOCH), "a person answers a gate");
    }
}
