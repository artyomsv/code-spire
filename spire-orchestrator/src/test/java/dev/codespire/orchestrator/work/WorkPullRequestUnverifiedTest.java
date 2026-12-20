package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkAcceptance;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.contract.work.WorkVerification;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What a pull request says about a build delivered without verification (ADR-046, amended 2026-12-20): that it was
 * not verified, why, who accepted it and with which note; and nothing at all when every build passed.
 */
class WorkPullRequestUnverifiedTest {
    static final Instant AT = Instant.parse("2026-12-20T10:15:30Z");

    static WorkExecution built(String run, String head) {
        return new WorkExecution(run, new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "c".repeat(64)), head, null, null, null, null);
    }

    static WorkExecution passed(String run, String head) {
        return built(run, head).verified(new WorkVerification(UUID.randomUUID(), head, WorkVerification.Outcome.PASSED, null,
                List.of(new WorkVerification.CheckResult("TEST-check", 0, 1, ""))));
    }

    static WorkExecution accepted(String run, String head, String reason, String resolver, String note) {
        return built(run, head).verified(new WorkVerification(UUID.randomUUID(), head, WorkVerification.Outcome.UNVERIFIED, reason, List.of()))
                .accepted(new WorkAcceptance(UUID.randomUUID(), resolver, note, AT));
    }

    @Test
    void aVerifiedBuildAddsNothing() {
        assertEquals("", WorkPullRequestUnverified.section(null, passed("TEST-run", "b".repeat(40)), Map.of()));
        WorkSteps steps = WorkSteps.of(1).completedWith(new WorkSteps.StepResult(0, passed("TEST-run", "b".repeat(40)), false, true));
        assertEquals("", WorkPullRequestUnverified.section(steps, passed("TEST-run", "b".repeat(40)), Map.of()));
        assertEquals("", WorkPullRequestUnverified.section(null, null, Map.of()));
    }

    @Test
    void anAcceptedBuildSaysItWasNotVerifiedAndWhoAcceptedIt() {
        WorkExecution delivered = accepted("TEST-run", "b".repeat(40), "no_checks_declared", "TEST-subject", "TEST-this repository has no checks");

        String section = WorkPullRequestUnverified.section(null, delivered, Map.of("TEST-subject", "TEST-Operator Name"));

        assertTrue(section.startsWith("\n\n**Not verified.**"), section);
        assertTrue(section.contains("`no_checks_declared`"), section);
        assertTrue(section.contains("Accepted by TEST-Operator Name on 2026-12-20: TEST-this repository has no checks"), section);
        assertFalse(section.contains("Step "), "an item without plan steps names no step");
    }

    @Test
    void eachAcceptedStepIsNamedAndAPassedOneIsNot() {
        WorkExecution second = accepted("TEST-run-2", "2".repeat(40), "tool_missing", "TEST-subject", "TEST-second note");
        WorkSteps steps = WorkSteps.of(3)
                .completedWith(new WorkSteps.StepResult(0, passed("TEST-run-1", "1".repeat(40)), false, true))
                .completedWith(new WorkSteps.StepResult(1, second, false, true))
                .completedWith(new WorkSteps.StepResult(2, accepted("TEST-run-3", "3".repeat(40), "no_checks_declared", "TEST-other", "TEST-third note"), false, true));

        String section = WorkPullRequestUnverified.section(steps, passed("TEST-run-3", "3".repeat(40)), Map.of("TEST-subject", "TEST-Name"));

        assertFalse(section.contains("Step 1:"), section);
        assertTrue(section.contains("- Step 2: `tool_missing`. Accepted by TEST-Name on 2026-12-20: TEST-second note"), section);
        assertTrue(section.contains("- Step 3: `no_checks_declared`. Accepted by an operator on 2026-12-20: TEST-third note"), section);
        assertFalse(section.contains("TEST-other"), "a subject is an opaque id and is never posted");
    }

    @Test
    void theDirectoryIsAskedOnceForTheResolversAndOnlyWhenABuildWasAccepted() {
        List<List<String>> asked = new java.util.ArrayList<>();
        java.util.function.Function<java.util.Collection<String>, List<dev.codespire.orchestrator.operator.OperatorDirectory.Operator>> directory = subjects -> {
            asked.add(List.copyOf(subjects));
            return List.of(new dev.codespire.orchestrator.operator.OperatorDirectory.Operator("TEST-subject", "TEST-username", " "),
                    new dev.codespire.orchestrator.operator.OperatorDirectory.Operator("TEST-other", "", "TEST-Display Name"));
        };
        assertEquals("", WorkPullRequestUnverified.section(null, passed("TEST-run", "b".repeat(40)), directory));
        assertTrue(asked.isEmpty(), "a verified build reads no directory");

        WorkSteps steps = WorkSteps.of(2)
                .completedWith(new WorkSteps.StepResult(0, accepted("TEST-run-1", "1".repeat(40), "no_checks_declared", "TEST-subject", "TEST-first"), false, true))
                .completedWith(new WorkSteps.StepResult(1, accepted("TEST-run-2", "2".repeat(40), "no_checks_declared", "TEST-other", "TEST-second"), false, true));
        String section = WorkPullRequestUnverified.section(steps, null, directory);

        assertEquals(List.of(List.of("TEST-subject", "TEST-other")), asked);
        assertTrue(section.contains("Accepted by TEST-username on"), "a blank display name falls back to the username: " + section);
        assertTrue(section.contains("Accepted by TEST-Display Name on"), section);
    }

    @Test
    void aNoteCannotMentionAnyoneOrLeaveItsLine() {
        WorkExecution delivered = accepted("TEST-run", "b".repeat(40), "no_checks_declared", "TEST-subject", "TEST-note @TEST-person <b>bold</b>\n# TEST-heading");

        String section = WorkPullRequestUnverified.section(null, delivered, Map.of("TEST-subject", "TEST-name @TEST-other"));

        assertFalse(section.contains("@TEST-person"), section);
        assertFalse(section.contains("@TEST-other"), section);
        assertFalse(section.contains("<b>"), section);
        assertFalse(section.contains("\n# TEST-heading"), section);
    }

    @Test
    void aBuildThatSkippedVerificationSaysSoAndNamesNobody() {
        WorkExecution delivered = built("TEST-run", "b".repeat(40)).verified(new WorkVerification(UUID.randomUUID(), "b".repeat(40),
                WorkVerification.Outcome.UNVERIFIED, "no_checks_declared", List.of())).accepted(WorkAcceptance.ofPolicy(AT));

        String section = WorkPullRequestUnverified.section(null, delivered, subjects -> fail("nobody accepted it, so no name is read"));

        assertTrue(section.startsWith("\n\n**Not verified.**"), section);
        assertTrue(section.contains("No check commands are set for this repository"), section);
        assertFalse(section.contains("Accepted by"), section);
    }
}
