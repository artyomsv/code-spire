package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.Diff;
import dev.codespire.llm.PromptSize;
import dev.codespire.llm.VerifyParser;
import dev.codespire.llm.VerifyPrompt;
import dev.codespire.worker.adapters.WorkerLlmProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The 7c verify call of the API replay: the orchestrator's choice to verify ({@code ResultSaga.verifyThenPost}: a
 * degraded result or one with nothing MINOR or higher posts at once) and {@link VerifyWorker}'s call, which fails open:
 * a failed call or an unreadable answer keeps every finding and adds the worker's note.
 */
final class ReplayVerify {

    static final String CALL = "verify";

    private final WorkerLlmProvider.LlmClient client;
    private final ApiReplayPipeline.Meter meter;

    ReplayVerify(WorkerLlmProvider.LlmClient client, ApiReplayPipeline.Meter meter) {
        this.client = client;
        this.meter = meter;
    }

    ReviewResult verified(ReviewResult result, Diff diff) {
        if (result.degraded() || result.findings() == null
                || result.findings().stream().noneMatch(VerifyPrompt::checkable)) {
            return result;
        }
        VerifyPrompt.Built built = VerifyPrompt.build(result.findings(), diff.files());
        if (built == null) {
            return result;
        }
        // Admitted outside the fail-open guard: a spend cap stops the run, it does not post the head unverified.
        meter.admit(List.of(built.prompt()), client.params());
        Completion completion;
        try {
            completion = PaidCalls.complete(meter.named(CALL, client.provider()), client.params(),
                    new PaidCalls.Call(built.prompt(), PromptSize.WITHIN_DEFAULT));
        } catch (RuntimeException e) {
            System.err.println("The verify call failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return unverified(result, "the verify call failed");
        }
        Set<Integer> refuted = VerifyParser.refuted(completion.text(), built.checked().size());
        if (refuted == null) {
            return unverified(result, "the verify call's answer could not be read");
        }
        return VerifyWorker.withoutRefuted(result, built.checked(), refuted);
    }

    /** The note {@code VerifyWorker.unverified} adds. */
    private static ReviewResult unverified(ReviewResult result, String reason) {
        List<String> notes = new ArrayList<>(result.inputNotes());
        notes.add("The findings were not verified: " + reason + ".");
        return result.withInputNotes(notes);
    }
}
