package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import java.util.List;

/** What {@link HeldPublication} says of a publication that is over. */
record PublicationResults(RunFailures failures) {

    /** @param pushed whether a commit reached the forge, or null when nobody can say */
    RunResult failed(WorkRunStore.Held held, String detail, Boolean pushed) {
        return PushFacts.of(failures.ofPublication(held.execution().execution(), held.permit(), "PUBLISHER_FAILED", detail)
                .withUsage(held.ready().tokenUsage()), pushed);
    }

    static RunResult finished(WorkRunStore.Held held, String pushedRef, List<RunResult.BlockedChange> blocked) {
        return new RunResult.RunFinished(held.execution().runId(), pushedRef, held.ready().changedPaths(), blocked,
                held.ready().tokenUsage(), false, List.of());
    }
}
