package dev.codespire.orchestrator.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import dev.codespire.http.usage.ForgeApiCounters;
import dev.codespire.http.usage.ForgeApiFlush;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jboss.logging.Logger;

import java.util.UUID;

/**
 * Publishes what this instance counted of its forge API requests on {@code cs.forge-api-usage}, once a minute and
 * once more when it stops. Only the wiring is here; the step itself is {@link ForgeApiFlush}. The counters come from
 * {@link ForgeApiCountersProducer}, never from this class: this one needs the outgoing channel, and counting must not.
 */
@ApplicationScoped
public class ForgeApiUsageFlush {

    /** This process, for as long as it lives: the receiver adds up the counts of different instances. */
    static final String INSTANCE_ID = "spire-orchestrator-" + UUID.randomUUID();

    private static final Logger LOG = Logger.getLogger(ForgeApiUsageFlush.class);

    @Inject
    ForgeApiCounters counters;

    @Inject
    @Channel("forge-api-usage-out")
    Emitter<ForgeApiUsageReported> emitter;

    // Delayed: a first tick at startup can run before the outgoing channel is wired, and the emitter then fails.
    @Scheduled(every = "${spire.forge-api-usage.flush-interval:60s}", delayed = "30s",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void flush() {
        new ForgeApiFlush(counters, INSTANCE_ID).flush(message -> ForgeApiFlush.await(emitter.send(message)))
                .ifPresent(unsent -> LOG.warnf(unsent,
                        "Forge API usage was not published; it is sent again with the next window"));
    }

    void onStop(@Observes ShutdownEvent event) {
        flush();
    }
}
