package dev.codespire.orchestrator.usage;

import dev.codespire.http.usage.ForgeApiCounters;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/**
 * The one set of forge API counters of this instance: every forge client it builds reports here.
 *
 * <p>Its own class on purpose, apart from {@link ForgeApiUsageFlush}. A producer inside the flush class tied the
 * counters to the outgoing channel: a scheduled task that built a forge client before the channels were wired failed
 * with SRMSG00019 (seen live on 2026-12-19, at the first tick after a start). Counting must need nothing but this.
 */
@ApplicationScoped
public class ForgeApiCountersProducer {

    /** A singleton and not a proxied bean: the counters are a final class with their own lock. */
    @Produces
    @Singleton
    ForgeApiCounters forgeApiCounters() {
        return new ForgeApiCounters();
    }
}
