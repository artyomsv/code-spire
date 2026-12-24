package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;

/** A run that ended, observed or not, and the last things its result is told: what its agent left, and what was pushed. */
record EndedRun(RunLauncher.Launch launch, LatePublish publisher, PublisherOutcome outcome) {

    RunResult explained(RunResult result, RunFailures failures) {
        RunResult told = new HeldResults(failures, launch.work()).explained(result, outcome);
        return PushFacts.attached(told, outcome, publisher.silence());
    }
}
