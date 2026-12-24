package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;

/**
 * Adds to a failed run whether a commit of it reached the forge, from what its publisher said (artyomsv/code-spire#626).
 * Null is "not known", and it is the answer whenever nobody can vouch for the publisher: a person who reads "nothing was
 * pushed" starts the run again.
 */
final class PushFacts {

    private PushFacts() {
    }

    /**
     * @param publisherNeverRan whether the unit's publisher was to run after the agent and was never started
     */
    static RunResult attached(RunResult result, RunLauncher.Launch launch, PublisherOutcome outcome,
                              boolean publisherNeverRan) {
        if (!(result instanceof RunResult.RunFailed failed)) {
            return result;
        }
        // A held build, a draft and a review have a publisher that cannot push, so its silence is an answer too.
        boolean cannotPush = launch.wrapper() != null;
        Boolean reported = outcome.pushed();
        return of(failed, reported == null && (cannotPush || publisherNeverRan) ? Boolean.FALSE : reported);
    }

    static RunResult.RunFailed of(RunResult.RunFailed failed, Boolean pushed) {
        return failed.withFacts(RunFailureFacts.orNone(failed.facts()).withPushed(pushed));
    }
}
