package dev.codespire.orchestrator.factory;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import java.util.Set;

/** Which runs still take a cancel or a steer. {@link RunResource} asks before it sends one, so it can answer 404 or 409. */
@ApplicationScoped
class LiveRuns {

    /**
     * An uncertain dispatch may be executing right now, which is the entire premise of the state, so it is exactly when a stop
     * is wanted. A control record for a run that nobody is running is passed over quietly by every replica.
     */
    private static final Set<String> LIVE = Set.of(FactoryRunProjection.QUEUED, FactoryRunProjection.RUNNING,
            FactoryRunProjection.DISPATCH_UNCERTAIN);

    @Inject
    FactoryRunProjection runs;

    @Inject
    RunCancels cancels;

    /**
     * The run exists and has not finished, or the caller is told which of those is false.
     *
     * @param verb what the caller was trying to do, so the 409 names it
     */
    void requireLive(String runId, String verb) {
        FactoryRunProjection.RunView run = runs.find(runId).orElseThrow(() -> new NotFoundException("no such run: " + runId));
        if (!LIVE.contains(run.status())) {
            throw RunResource.conflict("run " + runId + " is " + run.status() + " and cannot be " + verb
                    + "; only a queued, running or unresolved run accepts control.");
        }
    }

    /** Also one that failed only to be sent and is sent again: its cancel must be there before its command is. */
    void requireCancellable(String runId) {
        if (!cancels.isSentAgain(runId)) {
            requireLive(runId, "cancelled");
        }
    }
}
