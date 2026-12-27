package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.reactive.messaging.kafka.Record;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jboss.logging.Logger;

/**
 * The last results that the broker did not take, of the runs that keep none in the database: a {@code /fix}, a manual run, a
 * draft and a review. Each is sent again until the broker takes it, and its run stays in hand meanwhile, so a drain waits for
 * it (artyomsv/code-spire#678). A run is kept here and in the hand under one lock, so each that is kept is also paid.
 * They are only in memory: one that a stop finds here is lost, and the log names its run.
 */
@ApplicationScoped
public class OwedResults {

    private static final Logger LOG = Logger.getLogger(OwedResults.class);

    @Inject
    WorkInHand hand;

    @Inject
    @Channel("run-results-out")
    Emitter<Record<String, RunResult>> results;

    @ConfigProperty(name = "spire.run.result-ack-seconds")
    long resultAckSeconds;

    private final Map<String, Owed> kept = new LinkedHashMap<>();

    /** @param whenTaken what its run still does once the result is out */
    private record Owed(RunResult result, Runnable whenTaken) {
    }

    /** Called while the run is still in hand, so there is no moment in which a drain sees neither. */
    void keep(RunResult result, Runnable whenTaken) {
        synchronized (kept) {
            hand.owe(result.runId());
            kept.put(result.runId(), new Owed(result, whenTaken));
        }
    }

    /**
     * It ends at the first one that the broker did not take: a broker that is away costs one wait, not one for each result.
     * That one goes to the end of the line, so one that is always refused holds no other back.
     */
    @Scheduled(every = "${spire.run.work-recovery:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void send() {
        LaneResults broker = new LaneResults(results, resultAckSeconds);
        for (Owed owed : waiting()) {
            if (!broker.emit(owed.result())) {
                goesLast(owed);
                return;
            }
            LOG.infof("run %s: its result is out now", owed.result().runId());
            taken(owed);
        }
    }

    private void goesLast(Owed owed) {
        synchronized (kept) {
            if (kept.remove(owed.result().runId(), owed)) {
                kept.put(owed.result().runId(), owed);
            }
        }
    }

    private void taken(Owed owed) {
        try {
            owed.whenTaken().run();
        } finally {
            synchronized (kept) {
                if (kept.remove(owed.result().runId(), owed)) {
                    hand.paid(owed.result().runId());
                }
            }
        }
    }

    private List<Owed> waiting() {
        synchronized (kept) {
            return List.copyOf(kept.values());
        }
    }
}
