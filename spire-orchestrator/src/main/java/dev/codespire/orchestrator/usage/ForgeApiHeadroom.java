package dev.codespire.orchestrator.usage;

import dev.codespire.orchestrator.usage.ForgeApiUsageStore.LimitRow;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Whether an account has requests to spare for work that can wait. The mark is the bell's own
 * ({@code spire.forge-api-usage.low-percent}), so a scan stops when the bell says that the account runs low. The stored
 * count is what the instances last reported, up to about a minute ago.
 */
@ApplicationScoped
public class ForgeApiHeadroom {

    /** The bucket that every tracker read is counted in. */
    private static final String REST = "core";

    @Inject
    ForgeApiUsageStore store;

    @ConfigProperty(name = "spire.forge-api-usage.low-percent", defaultValue = "10")
    int lowPercent;

    /** When {@code source} has its requests back; empty when it is not low, or its forge states no limit. */
    public Optional<Instant> lowUntil(String source) {
        return lowUntil(store.limits(), source, new Mark(Instant.now(), lowPercent));
    }

    record Mark(Instant now, int lowPercent) {
    }

    static Optional<Instant> lowUntil(List<LimitRow> limits, String source, Mark mark) {
        return limits.stream()
                .filter(limit -> limit.source().equals(source) && limit.resource().equals(REST))
                .filter(limit -> limit.isLow(mark.now(), mark.lowPercent()))
                .map(LimitRow::resetAt).findFirst();
    }
}
