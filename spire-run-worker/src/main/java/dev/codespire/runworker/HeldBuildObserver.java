package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunEventRecord;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.util.Map;
import org.jboss.logging.Logger;

/** What {@link WorkRunWorker} is told while a held build runs. Its unit is never released: publication resumes from it. */
final class HeldBuildObserver implements RunObserver {
    /** The worker's category, so these lines read in its log as they always have. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private final WorkRunWorker worker;
    private final RunCommand.ExecuteWorkRun command;

    HeldBuildObserver(WorkRunWorker worker, RunCommand.ExecuteWorkRun command) {
        this.worker = worker;
        this.command = command;
    }

    @Override
    public void event(RunEventRecord record) {
        worker.transcript.emit(record, (sent, error) -> {
            if (error != null) {
                LOG.warnf("run %s: transcript event %d was refused by the broker (%s)",
                        record.runId(), record.sequence(), error.getClass().getSimpleName());
            }
        });
    }

    @Override
    public void unitCreated(String unitId, RunNotes notes) {
        String id = command.runId();
        RunHandle handle = new RunHandle(id, unitId);
        worker.registry.register(id, command.execution().harness(), handle, notes);
        worker.store.recordUnit(id, unitId);
        worker.leases.recordUnit(id, unitId);
        worker.results.post(new RunResult.RunStarted(id, unitId, command.execution().payer()));
        if (worker.cancelled(id) || worker.store.revoked(command)) {
            worker.registry.cancel(id);
            worker.runtime.cancel(handle);
        }
    }

    @Override
    public RunUnitSpec startUnit(RunUnitSpec saved) {
        return worker.reads.started(saved);
    }

    /** On an arm that gates after the agent: a cancelled or revoked build gets no gate, which would hold the write credential. */
    @Override
    public boolean mayPublish() {
        return worker.publicationAllowed(command);
    }

    @Override
    public Map<String, String> storeEnvironment(StoreReport seen) {
        if (command.store() == null) {
            return Map.of();
        }
        return worker.uploads.forGate(new KeptWorkUploads.Gate(command.runId(), worker.runtime.publishWindow()), seen);
    }

    /** Only a build that asked for a store, has work, and may still be published. A stop is asked for by the caller. */
    @Override
    public RunResult workKept(RunHandle handle, RunResult decided, StoreReport seen) {
        if (command.store() == null || !(decided instanceof RunResult.RunWorkReady ready) || ready.empty()
                || !(worker.runtime instanceof PublicationRuntime publication) || !mayPublish()) {
            return decided;
        }
        KeptWorkUploads.Kept kept = new KeptWorkUploads.Kept(handle, ready, seen, this::isAbandoned);
        return ready.withHeldIn(worker.uploads.keep(publication, kept));
    }

    @Override
    public boolean isAbandoned() {
        return worker.registry.isAbandoned(command.runId());
    }

    @Override
    public void credentialObserved(RunCredentialObserved observed) {
        // It waits: the failure that needs these numbers must not come before them. It never throws: it answers false.
        if (!worker.results.report(observed)) {
            LOG.warnf("run %s: the broker did not confirm the limit numbers of its credential; they may be lost", observed.runId());
        }
    }

    @Override
    public void unitReleased() {
        throw new IllegalStateException("A held build must retain its workspace");
    }
}
