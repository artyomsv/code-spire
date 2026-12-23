package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunWorkerStatus;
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
                || status.buildSlots() == null || status.buildSlots() < 0 || status.sequence() < 1) {
            return;
        }
        try {
            workers.keep(status);
        } catch (RuntimeException unstored) {
            LOG.warnf(unstored, "the status of run worker %s was not stored; the next one follows", status.workerId());
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
