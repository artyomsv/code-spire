package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.contract.store.HostPlace;
import dev.codespire.secrets.WithoutText;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.concurrent.CompletionStage;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

/** Stores what each run worker says of its slots. */
@ApplicationScoped
public class RunWorkerStatusConsumer {

    private static final Logger LOG = Logger.getLogger(RunWorkerStatusConsumer.class);

    /** No topic has so many partitions; a higher number is a broken status. */
    static final int HIGHEST_PARTITION = 99_999;

    @Inject
    RunWorkers workers;

    /**
     * Always acknowledges: a status that cannot be stored costs 30 seconds, and the next one says the same. A record
     * the deserializer dropped arrives as a null payload.
     */
    @Incoming("run-worker-status-in")
    @Blocking
    public CompletionStage<Void> onStatus(Message<RunWorkerStatus> record) {
        keep(record.getPayload());
        return record.ack();
    }

    /** A broken status is dropped: the first row closes the gate, and it would do so for a worker that never reports. */
    void keep(RunWorkerStatus status) {
        if (status == null || isBlank(status.workerId()) || isBlank(status.arm())
                || status.buildSlots() == null || status.buildSlots() < 0 || status.sequence() < 1 || namesABrokenPartition(status)
                || namesABrokenHost(status)) {
            return;
        }
        try {
            workers.keep(status);
        } catch (RuntimeException unstored) {
            // The database quotes the refused row.
            LOG.warnf(WithoutText.of(unstored), "the status of run worker %s was not stored; the next one follows",
                    WorkerStatusText.id(status.workerId()));
        }
    }

    /** The messaging library reads -1 as "no partition given", so the command would go to any worker while this one is charged for it. */
    private static boolean namesABrokenPartition(RunWorkerStatus status) {
        return status.partitions() != null
                && status.partitions().stream().anyMatch(partition -> partition < 0 || partition > HIGHEST_PARTITION);
    }

    /** Such a worker would read no build of its own host, and no build without a host may go to it either. */
    private static boolean namesABrokenHost(RunWorkerStatus status) {
        return status.host() != null && !HostPlace.isHost(status.host());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
