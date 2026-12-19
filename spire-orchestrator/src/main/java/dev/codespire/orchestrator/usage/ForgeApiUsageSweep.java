package dev.codespire.orchestrator.usage;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.time.Instant;

/** Deletes forge API counts older than the dashboard's longest period. */
@ApplicationScoped
public class ForgeApiUsageSweep {

    /** The dashboard's longest period is 90 days; nothing reads an older count. */
    static final Duration KEPT = Duration.ofDays(90);

    private static final Logger LOG = Logger.getLogger(ForgeApiUsageSweep.class);

    @Inject
    ForgeApiUsageStore store;

    @Scheduled(every = "24h", delayed = "10m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void sweep() {
        int deleted = store.deleteUsageBefore(Instant.now().minus(KEPT));
        if (deleted > 0) {
            LOG.infof("swept %d forge API usage row(s) older than %s", deleted, KEPT);
        }
    }
}
