package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand.PublishWorkRun;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.RunHandle;
import java.util.Optional;

/** Only the claimant may convert a saved image failure to evidence that nothing was pushed. */
record FailedPublisherPull(WorkRunWorker worker) {
    /** True when this call must not proceed to creation. An uncertain answer leaves the claim recoverable. */
    boolean settle(WorkRunStore.Held held, RunHandle handle) {
        PublishWorkRun request = held.permit();
        String image = held.unit().publisher().image();
        WorkerStopped.check(worker.registry::isStopping);
        Optional<PublisherPullRows.Generation> generation = worker.pulls.current(request, image);
        if (generation.isEmpty()) {
            return false;
        }
        PublicationRuntime arm = (PublicationRuntime) worker.runtime;
        if (!arm.publisherGone(handle, request.permit().deliveryAttemptId()) || arm.isWholeOnDisk(handle)) {
            return false;
        }
        var pull = generation.orElseThrow();
        return switch (((PublisherImages) arm).inspectPublisherImage(image)) {
            case PRESENT -> {
                if (worker.pulls.restored(request, image, pull.id())) yield false;
                // A completed fetch can also remove the generation. Check who still holds the permit.
                yield worker.store.find(request.runId())
                        .filter(row -> StoredWork.isCurrentClaim(worker, request, row)).isEmpty();
            }
            case INSPECTION_FAILED -> {
                HeldPublication.returnUnstarted(worker, request);
                yield true;
            }
            case ABSENT -> {
                if (pull.failure().isEmpty()) yield false;
                finish(held, pull.failure().orElseThrow());
                yield true;
            }
        };
    }

    /** Fence a concurrent start, recovery or replacement permit in the terminal update itself. */
    private void finish(WorkRunStore.Held held, PublisherImages.Fetch failure) {
        PublishWorkRun request = held.permit();
        String detail = "The publication host could not pull the publisher image (" + failure.name()
                + "). Check image availability and registry access on the publication host.";
        RunResult result = new PublicationResults(worker.failures).failed(held, detail, false);
        if (worker.cancelled(request.runId()) || worker.store.revoked(held.execution())) {
            result = worker.cancelledResult(held.execution(), result);
        }
        byte[] sealed = worker.store.encode(request.runId(), "final", result.withPayer(held.execution().execution().payer()));
        WorkerStopped.check(worker.registry::isStopping);
        worker.places.endsOwnedUnstarted(request, sealed, worker.leases.ownerId());
    }
}
