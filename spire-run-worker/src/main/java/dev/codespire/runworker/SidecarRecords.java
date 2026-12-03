package dev.codespire.runworker;

import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.ModelLimits;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.secrets.SecretScrub;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;

/**
 * What a unit's sidecars saw, read together once the agent is gone and before destroy removes them: the egress proxy's
 * attempts ({@link EgressResults}) and the model proxy's report ({@link ModelProxyResults}). Neither read fails a run.
 */
record SidecarRecords(List<RunResult.EgressAttempt> egress, ModelProxyReport modelProxy) {

    /** The launcher's category, so the warning reads in the log as it did before it moved here. */
    private static final Logger LOG = Logger.getLogger(RunLauncher.class);

    /** Tell the caller the vendor's limit line, once, before the terminal result. Never throws: it is bookkeeping. */
    void publishObservation(String runId, RunObserver observer) {
        try {
            observation(runId).ifPresent(observer::credentialObserved);
        } catch (RuntimeException e) {
            LOG.warnf("run %s: its credential observation could not be published (%s)",
                    runId, e.getClass().getSimpleName());
        }
    }

    /** The vendor's last limit line for this run's credential, when the model proxy logged one. */
    Optional<RunCredentialObserved> observation(String runId) {
        ModelLimits limits = modelProxy.lastLimits();
        if (limits == null) {
            return Optional.empty();
        }
        return Optional.of(new RunCredentialObserved(runId, limits.observedAt(), limits.numbers()));
    }

    static SidecarRecords read(RunRuntime runtime, RunHandle handle, SecretScrub scrub) {
        return new SidecarRecords(EgressResults.read(runtime, handle, scrub), ModelProxyResults.read(runtime, handle));
    }
}
