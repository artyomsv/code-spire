package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.contract.event.RunWorkArtifact;
import java.util.Map;

/** What a cancelled held run reports: its usage is kept, and a push that already happened stays reported. */
final class HeldCancellation {

    private HeldCancellation() {
    }

    static RunResult resultOf(RunFailures failures, RunCommand.ExecuteWorkRun command, RunResult result) {
        // A push that already happened stays reported. Cancellation cannot undo a forge write.
        if (result instanceof RunResult.RunFinished finished && finished.pushedRef() != null) {
            return result;
        }
        return failures.of(command.execution(), "CANCELLED",
                "The held run was cancelled; its unpublished workspace is retained").withUsage(usageOf(result))
                .withFacts(result instanceof RunResult.RunFailed failed ? failed.facts() : null);
    }

    private static Map<String, Long> usageOf(RunResult result) {
        return switch (result) {
            case RunResult.RunWorkReady ready -> ready.tokenUsage();
            // Never stored here: a draft run is launched read-only by the dispatcher, outside this worker.
            case RunWorkArtifact artifact -> artifact.tokenUsage();
            // Never stored here either: a review run is launched on the review lane, outside this worker.
            case RunReviewArtifact review -> review.tokenUsage();
            case RunResult.RunFinished finished -> finished.tokenUsage();
            case RunResult.RunFailed failed -> failed.tokenUsage();
            case RunResult.RunStarted ignored -> null;
            case dev.codespire.contract.event.RunPublicationClaimed ignored -> null;
            case dev.codespire.contract.event.RunPublicationParked ignored -> null;
            case RunCredentialObserved ignored -> null;
            case RunWorkStoreUnavailable ignored -> null;
            case RunWorkHeldElsewhere ignored -> null;
        };
    }
}
