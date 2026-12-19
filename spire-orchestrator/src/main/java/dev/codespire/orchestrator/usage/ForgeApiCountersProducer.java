package dev.codespire.orchestrator.usage;

import dev.codespire.http.usage.ForgeApiCounters;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/** The one set of forge API counters of this orchestrator instance: every GitHub client it builds reports here. */
@ApplicationScoped
public class ForgeApiCountersProducer {

    /** A singleton and not a proxied bean: the counters are a final class with their own lock. */
    @Produces
    @Singleton
    ForgeApiCounters forgeApiCounters() {
        return new ForgeApiCounters();
    }
}
