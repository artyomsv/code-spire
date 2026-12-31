package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand.PublishWorkRun;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.RunHandle;
import java.sql.Timestamp;
import java.util.Optional;

/** Only the claimant may convert a saved image failure to evidence that nothing was pushed. */
record FailedPublisherPull(WorkRunWorker worker) {
    /** True when this call must not proceed to creation. An uncertain answer leaves the claim recoverable. */
    boolean settle(WorkRunStore.Held held, RunHandle handle) {
        PublishWorkRun request = held.permit();
        String image = held.unit().publisher().image();
        if (worker.registry.isStopping() || !worker.publicationAllowed(held.execution())) {
            return false; // Normal cancellation and stop handling.
        }
        PublicationRuntime arm = (PublicationRuntime) worker.runtime;
        if (!arm.publisherGone(handle, request.permit().deliveryAttemptId()) || arm.isWholeOnDisk(handle)) {
            return false;
        }
        Optional<PublisherImages.Fetch> failure = worker.pulls.failure(request, image);
        if (failure.isEmpty()) {
            return false;
        }
        return switch (worker.pulls.inspect((PublisherImages) arm, request, image)) {
            case PRESENT, DECLINE -> false;
            case INSPECTION_FAILED -> {
                worker.declined.giveBackUnstarted(request);
                yield true;
            }
            case FAILED -> {
                finish(held, failure.orElseThrow());
                yield true;
            }
        };
    }

    /** Fence a concurrent start, recovery or replacement permit in the terminal update itself. */
    private void finish(WorkRunStore.Held held, PublisherImages.Fetch failure) {
        PublishWorkRun request = held.permit();
        String detail = "Docker could not pull the publisher image (" + failure.name()
                + "). Check the image reference, registry access and credentials on the publication host.";
        RunResult result = new PublicationResults(worker.failures).failed(held, detail, false)
                .withPayer(held.execution().execution().payer());
        byte[] sealed = worker.store.encode(request.runId(), "final", result);
        WorkerStopped.check(worker.registry::isStopping);
        if (!worker.publicationAllowed(held.execution())) {
            return;
        }
        worker.store.update("""
                UPDATE runworker.work_run SET final_result=?,state='finished',release_pending=false,updated_at=now()
                WHERE run_id=? AND state='publishing' AND final_result IS NULL AND publisher_started_at IS NULL
                  AND permit_id=? AND permit_issued_at=? AND published_on=?
                  AND EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.owner_id=?)
                """, sealed, request.runId(), request.permit().deliveryAttemptId(), Timestamp.from(request.permit().issuedAt()),
                worker.host.id(), worker.leases.ownerId());
    }
}
