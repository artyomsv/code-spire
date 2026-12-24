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

    /** What it means that a publisher did not say whether it pushed. */
    enum Silence {
        /** Its log may be lost, so nobody can tell. */
        UNKNOWN,
        /** It cannot push, or it never ran. */
        NOTHING_PUSHED
    }

    static RunResult attached(RunResult result, PublisherOutcome outcome, Silence silence) {
        if (!(result instanceof RunResult.RunFailed failed)) {
            return result;
        }
        Boolean reported = outcome.pushed();
        return of(failed, reported == null && silence == Silence.NOTHING_PUSHED ? Boolean.FALSE : reported);
    }

    static RunResult.RunFailed of(RunResult.RunFailed failed, Boolean pushed) {
        return failed.withFacts(RunFailureFacts.orNone(failed.facts()).withPushed(pushed));
    }
}
