package dev.codespire.contract.event;

import dev.codespire.contract.command.RunCommand;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.HarnessPayer;
import dev.codespire.contract.work.WorkDraftBinding;
import dev.codespire.contract.work.WorkRunBinding;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunResultTest {

    private static RunResult.RunFinished finished(String pushedRef, List<String> blocked,
                                                  Map<String, Long> usage) {
        return new RunResult.RunFinished("run::github:a/b:s:1", pushedRef,
                List.of("src/Foo.java"),
                blocked.stream().map(path -> new RunResult.BlockedChange(path, "MODIFIED")).toList(),
                usage, false, List.of());
    }

    @Test
    void aBlockedChangeNeedsAPathAndToleratesAnUnknownKind() {
        // Null kind is a real state, not a gap to fill: a row written before the kind was
        // carried has a path and nothing else, and inventing one would be worse than saying so.
        assertDoesNotThrow(() -> new RunResult.BlockedChange("Jenkinsfile", null));
        assertThrows(NullPointerException.class, () -> new RunResult.BlockedChange(null, "ADDED"));
    }

    @Test
    void aRunCanDeliverAndStillNotHaveFinished() {
        // Two facts that used to fight. Reporting the overrun as a failure hid a branch that is
        // really on the remote; reporting it as an ordinary finish asserted a clean delivery for an
        // agent killed mid-thought. The wire carries both, so the read model can too.
        RunResult.RunFinished delivered = finished("refs/heads/x", List.of(), null);
        assertFalse(delivered.deliveredUnfinished());

        RunResult.RunFinished unfinished = delivered.withAgentUnobserved(true);
        assertTrue(unfinished.deliveredUnfinished());
        assertEquals(delivered.pushedRef(), unfinished.pushedRef(),
                "the wither rebuilds every component; a dropped one is how this class of bug ships");
        assertEquals(delivered.changedPaths(), unfinished.changedPaths());
    }

    @Test
    void aRunThatDeliveredNothingIsNotDeliveredUnfinished() {
        // The flag alone is not the condition. A gate refusal and an empty run can BOTH be
        // unobserved, and neither put work on a branch — so a read model keying on the flag by
        // itself would give them a status that promises a ref they do not have.
        assertFalse(finished(null, List.of(), null).withAgentUnobserved(true).deliveredUnfinished());
        assertFalse(finished(null, List.of("ci.yml"), null).withAgentUnobserved(true).deliveredUnfinished());
    }

    @Test
    void unknownUsageIsNullAndSaysSoWithoutASecondFlag() {
        // The shape this replaces was (Long input, Long output, boolean usageUnknown): two
        // representations of one fact, free to disagree. (inputTokens=5, usageUnknown=true) was
        // constructible and meaningless, and a consumer reading the numbers while ignoring the flag
        // would price a run nobody measured.
        assertFalse(finished("refs/heads/x", List.of(), null).usageIsKnown());
        assertTrue(finished("refs/heads/x", List.of(), Map.of("INPUT", 12L)).usageIsKnown());
    }

    @Test
    void anEmptyUsageMapIsNotAMeasurement() {
        // Allowing it would make "measured nothing" and "measured, and it was all zero" the same
        // value — the fabricated zero ADR-023 exists to prevent, arriving through the wire.
        assertThrows(IllegalArgumentException.class,
                () -> finished("refs/heads/x", List.of(), Map.of()));
    }

    @Test
    void aRunCannotHaveBothPushedAndBeenRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> finished("refs/heads/x", List.of(".github/workflows/ci.yml"), null));
    }

    @Test
    void aRefusalIsRecognisableWithoutInspectingTwoFields() {
        RunResult.RunFinished refused = finished(null, List.of(".github/workflows/ci.yml"), null);

        assertTrue(refused.refused());
        assertFalse(finished("refs/heads/x", List.of(), null).refused());
    }

    @Test
    void aFailedRunMustNameItsCause() {
        // "read the logs" is not a failure cause (FR-F9): a failure with no named cause reaches an
        // operator as a row saying only that something went wrong.
        assertThrows(IllegalArgumentException.class,
                () -> new RunResult.RunFailed("run::github:a/b:s:1", " ", "detail", false, null, List.of()));
        assertEquals("SANDBOX_LOST",
                new RunResult.RunFailed("run::github:a/b:s:1", "SANDBOX_LOST", "gone", true, null, List.of()).cause());
    }

    @Test
    void failedRunKeepsBothTheMergeReportAndPublicationEvidence() throws Exception {
        var summary = new dev.codespire.contract.work.StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST merge"));
        UUID attempt = UUID.randomUUID();
        var failed = new RunResult.RunFailed("TEST-run", "GATE_REFUSED", "TEST gate", false, null, List.of())
                .withStepSummary(summary).unpublished(attempt).withFacts(RunFailureFacts.orNone(null)).withUsage(Map.of("INPUT", 1L))
                .withEgress(List.of()).withPayer(new HarnessPayer("TEST-member-id", 3)).withStepSummary(summary);
        assertEquals(summary, failed.stepSummary());
        assertEquals(attempt, failed.unpublishedAttemptId());
        assertEquals(RunFailureFacts.orNone(null), failed.facts());
        ObjectMapper mapper = new ObjectMapper();
        assertEquals(failed, mapper.readValue(mapper.writeValueAsBytes(failed), RunResult.class));
    }

    /** Each charged result, rebuilt every way it can be, on the wire and from a worker that names no payer. */
    @Test
    void everyChargedResultCarriesItsPayer() throws Exception {
        HarnessPayer payer = new HarnessPayer("TEST-member-id", 3);
        Map<String, Long> usage = Map.of("INPUT", 1L);
        String head = "a".repeat(40);
        ObjectMapper mapper = new ObjectMapper();

        for (RunResult result : List.of(
                new RunResult.RunFinished("TEST-run", null, List.of(), List.of(), usage, false, List.of())
                        .withPayer(payer).withAgentUnobserved(true).withEgress(List.of()),
                new RunResult.RunFailed("TEST-run", "WORKER_FAILED", "TEST-detail", true, null, List.of())
                        .withPayer(payer).withUsage(usage).withEgress(List.of()),
                new RunResult.RunWorkReady("TEST-run", new WorkRunBinding("TEST-item", 1,
                        UUID.fromString("00000000-0000-4000-8000-000000000001"), "b".repeat(64)), head, List.of(), usage, 1)
                        .withPayer(payer).withStepSummary(null).withStartFromHead(head).withEmpty(true).withEgress(List.of()),
                new RunWorkArtifact("TEST-run", new WorkDraftBinding("TEST-item", 1,
                        UUID.fromString("00000000-0000-4000-8000-000000000002"), WorkDraftBinding.Kind.SPEC, "d".repeat(64)),
                        "TEST-text", false, null, 1, List.of()).withPayer(payer).withUsage(usage).withEgress(List.of()),
                new RunReviewArtifact("TEST-run", new ReviewRunBinding("review::TEST-WS/TEST-REPO#1",
                        ReviewRunBinding.Kind.REVIEW, 1, head, "TEST-slot", 1), "TEST-text", false, usage, 1, List.of())
                        .withPayer(payer).withEgress(List.of()))) {
            assertEquals(payer, result.payer(), result.getClass().getSimpleName());
            ObjectNode older = mapper.valueToTree(result);
            assertEquals(result, mapper.treeToValue(older, RunResult.class));
            older.remove("payer");
            assertNull(mapper.treeToValue(older, RunResult.class).payer(), result.getClass().getSimpleName());
        }
    }

    @Test
    void aSafetyRefusalKeepsItsCanonicalCauseAndRetryFlagOnTheWire() throws Exception {
        RunFailureCause cause = RunFailureCause.PROMPT_SAFETY_REFUSED;
        RunResult.RunFailed failed = new RunResult.RunFailed("TEST-run", cause.name(), "exit 1", cause.isRetryable(), null, List.of())
                .withFacts(new RunFailureFacts(null, "TEST refusal", null, null, false));

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode json = mapper.valueToTree(failed);
        assertEquals("PROMPT_SAFETY_REFUSED", json.get("cause").asText());
        assertFalse(json.get("retryable").asBoolean());
        assertEquals(failed, mapper.treeToValue(json, RunResult.class));
    }

    /** The CLAUDE.md trap: a component that one rebuild site forgets is dropped, and everything still compiles. */
    @Test
    void aFailuresFactsSurviveEveryRebuildAndTheWire() throws Exception {
        RunFailureFacts facts = new RunFailureFacts("TEST_code", "TEST message", "TEST-session", "TEST-request", false);
        RunResult.RunFailed failed = new RunResult.RunFailed("TEST-run", "WORKER_FAILED", "TEST-detail", true, null, List.of())
                .withFacts(facts).withPayer(new HarnessPayer("TEST-member-id", 3)).withUsage(Map.of("INPUT", 1L))
                .withEgress(List.of()).withStepSummary(null);
        assertEquals(facts, failed.facts());

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode json = mapper.valueToTree(failed);
        assertEquals(failed, mapper.treeToValue(json, RunResult.class));

        json.remove("facts");
        RunResult.RunFailed older = (RunResult.RunFailed) mapper.treeToValue(json, RunResult.class);
        assertNull(older.facts(), "a worker from before the facts sent none");
        assertEquals("TEST-detail", older.detail());
    }

    /** Each older constructor still makes a failure; the facts it does not name are null. */
    @Test
    void theConstructorsFromBeforeTheFactsStayValid() {
        HarnessPayer payer = new HarnessPayer("TEST-member-id", 3);
        RunResult.RunFailed failed = new RunResult.RunFailed("TEST-run", "WORKER_FAILED", "TEST", true, null, List.of(),
                payer, null);

        assertNull(failed.facts());
        assertEquals(payer, failed.payer());
    }

    @Test
    void anExecuteRunNeverPrintsACredential() {
        // A record prints every component, and log.info("dispatching {}", command) is the obvious
        // line to write. These are Tink ciphertext rather than plaintext, but a ciphertext in a log
        // is still a credential in a log: it survives rotation and it is attacker-collectable.
        RunCommand.ExecuteRun command = new RunCommand.ExecuteRun("run::github:a/b:s:1",
                new RepoRef("a", "b"), "https://github.com/a/b.git", "main", "abc123", "spire/run_1", "fix the bug", "CODEX",
                "gpt-5.6", "spire/agent:1", List.of("deploy/**"), 1800,
                "TINK-CIPHERTEXT-SCM", "TINK-CIPHERTEXT-HARNESS");

        String rendered = command.toString();

        assertFalse(rendered.contains("TINK-CIPHERTEXT-SCM"), rendered);
        assertFalse(rendered.contains("TINK-CIPHERTEXT-HARNESS"), rendered);
        assertTrue(rendered.contains("run::github:a/b:s:1"));
        assertTrue(rendered.contains("spire/agent:1"));
    }

    @Test
    void anExecuteRunNeedsAWallClock() {
        assertThrows(IllegalArgumentException.class, () -> new RunCommand.ExecuteRun("r",
                new RepoRef("a", "b"), "https://github.com/a/b.git", "main", "abc", "br", "p", "CODEX", "m", "img", List.of(), 0,
                null, null));
    }

    @Test
    void bothRunCommandsCarryTheirRunId() {
        // The reason this is a separate hierarchy from ActionCommand, which mandates reviewId().
        assertEquals("r1", new RunCommand.CancelRun("r1", "operator asked").runId());
        assertEquals("r2", new RunCommand.ExecuteRun("r2", new RepoRef("a", "b"), "https://github.com/a/b.git", "main", "abc", "br",
                "p", "CODEX", "m", "img", List.of(), 60, null, null).runId());
    }
}
