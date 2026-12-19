package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.usage.ForgeApiSourceLabels;
import dev.codespire.orchestrator.usage.ForgeApiUsageStore;
import dev.codespire.orchestrator.usage.ForgeApiUsageStore.LimitRow;
import dev.codespire.orchestrator.usage.ForgeApiUsageStore.RefusalRow;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * An account that is close to its forge's API rate limit, and an account the forge refused for a limit. One row per
 * account and bucket, never one per request. Both clear by themselves: a bucket resets, and a refusal ends at the time
 * the forge named. Not dismissable.
 *
 * <p>A row's text names the reset time and not the count left: the broadcaster pushes when the evaluated list changes,
 * and a count that moves with every request would push the bell once a minute for as long as an account is low.
 */
@ApplicationScoped
public class ForgeApiLimitAttentionRows {

    static final String LOW = "FORGE_API_LIMIT_LOW";
    static final String LIMITED = "FORGE_API_LIMITED";

    /** How long a refusal that named neither a reset time nor a wait stays open. */
    static final Duration UNKNOWN_REFUSAL_LASTS = Duration.ofHours(1);

    /** The usage block is on the dashboard. */
    private static final String DASHBOARD = "/";
    private static final String SECONDARY = "unknown";
    private static final int PERCENT = 100;
    private static final DateTimeFormatter AT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    @Inject
    ForgeApiUsageStore store;

    @Inject
    ForgeApiSourceLabels labels;

    @ConfigProperty(name = "spire.forge-api-usage.low-percent", defaultValue = "10")
    int lowPercent;

    void collect(List<AttentionView> rows) {
        ForgeApiSourceLabels.Directory directory = labels.directory();
        rows.addAll(new Stored(store.limits(), store.refusals()).rows(new Mark(Instant.now(), lowPercent),
                source -> directory.ownerOf(source).label()));
    }

    /** When the rows are read, and under which share of its limit a bucket is low. */
    record Mark(Instant now, int lowPercent) {

        /** Low only while the bucket has not reset: after its reset the stored numbers are no longer true. */
        boolean isLow(LimitRow limit) {
            return limit.resetAt().isAfter(now) && limit.remaining() * PERCENT < limit.limit() * lowPercent;
        }

        boolean isOpen(RefusalRow refusal) {
            return opensUntil(refusal).isAfter(now);
        }
    }

    /** What the store holds. Pure, so the rows are tested with no database. */
    record Stored(List<LimitRow> limits, List<RefusalRow> refusals) {

        List<AttentionView> rows(Mark mark, UnaryOperator<String> labelOf) {
            Stream<AttentionView> low = limits.stream().filter(mark::isLow)
                    .map(limit -> lowRow(mark.lowPercent(), limit, labelOf.apply(limit.source())));
            Stream<AttentionView> limited = refusals.stream().filter(mark::isOpen)
                    .map(refusal -> limitedRow(refusal, labelOf.apply(refusal.source())));
            return Stream.concat(low, limited).toList();
        }
    }

    /** When the forge takes requests again: its reset time, else its wait, else an hour after the refusal. */
    static Instant opensUntil(RefusalRow refusal) {
        if (refusal.resetAt() != null) {
            return refusal.resetAt();
        }
        if (refusal.retryAfterSeconds() != null) {
            return refusal.refusedAt().plusSeconds(refusal.retryAfterSeconds());
        }
        return refusal.refusedAt().plus(UNKNOWN_REFUSAL_LASTS);
    }

    private static AttentionView lowRow(int lowPercent, LimitRow limit, String label) {
        return new AttentionView(LOW, AttentionView.Severity.WARNING, label + " · " + bucketName(limit.resource()),
                label + " has less than " + lowPercent + "% of its " + bucketName(limit.resource())
                        + " API requests left at its forge until " + AT.format(limit.resetAt())
                        + ". Reviews on this account may be refused until then.", DASHBOARD);
    }

    private static AttentionView limitedRow(RefusalRow refusal, String label) {
        String what = SECONDARY.equals(refusal.resource()) ? "a secondary limit"
                : "its " + bucketName(refusal.resource()) + " API limit";
        return new AttentionView(LIMITED, AttentionView.Severity.WARNING,
                label + " · " + bucketName(refusal.resource()),
                "The forge refused a request of " + label + " for " + what + ". It accepts requests again at "
                        + AT.format(opensUntil(refusal)) + ".", DASHBOARD).withSince(refusal.refusedAt());
    }

    static String bucketName(String resource) {
        return switch (resource) {
            case "core" -> "REST";
            case "graphql" -> "GraphQL";
            case SECONDARY -> "secondary limit";
            default -> resource;
        };
    }
}
