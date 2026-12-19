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
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * An account that is close to its forge's API rate limit, and an account the forge refused for a limit. One row per
 * account and bucket, never one per request. Both clear by themselves: a bucket resets, and a refusal ends at the time
 * the forge named. Not dismissable.
 *
 * <p>Nothing in a row may move while its condition holds: the broadcaster pushes whenever the evaluated list changes.
 * So a low row names the reset time and not the count left, and a refused row has no {@code since} and names a time
 * only when the forge gave a reset: the stored refusal is replaced by every newer one, and its own time and a wait
 * counted from it would push the bell once a minute for as long as the account is refused.
 */
@ApplicationScoped
public class ForgeApiLimitAttentionRows {

    static final String LOW = "FORGE_API_LIMIT_LOW";
    static final String LIMITED = "FORGE_API_LIMITED";

    /** How long a refusal that named neither a reset time nor a wait stays open. */
    static final Duration UNKNOWN_REFUSAL_LASTS = Duration.ofHours(1);

    /** The usage block is on the dashboard. */
    private static final String DASHBOARD = "/";
    /** The forge's own bucket names, and the one the counters give a refusal that named no bucket. */
    private static final String REST = "core";
    private static final String GRAPHQL = "graphql";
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
        Stored stored = new Stored(store.limits(), store.refusals());
        Mark mark = new Mark(Instant.now(), lowPercent);
        if (!stored.raisesAny(mark)) {
            // Almost always: the account and provider lists are read only when a row will name one.
            return;
        }
        ForgeApiSourceLabels.Directory directory = labels.directory();
        rows.addAll(stored.rows(mark, source -> directory.ownerOf(source).label()));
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

        boolean raisesAny(Mark mark) {
            return limits.stream().anyMatch(mark::isLow) || refusals.stream().anyMatch(mark::isOpen);
        }

        List<AttentionView> rows(Mark mark, UnaryOperator<String> labelOf) {
            List<LimitRow> low = limits.stream().filter(mark::isLow).toList();
            List<RefusalRow> open = refusals.stream().filter(mark::isOpen).toList();
            Map<String, String> names = names(
                    Stream.concat(low.stream().map(LimitRow::source), open.stream().map(RefusalRow::source)).toList(),
                    labelOf);
            return Stream.concat(
                    low.stream().map(limit -> lowRow(mark.lowPercent(), limit, names.get(limit.source()))),
                    open.stream().map(refusal -> limitedRow(refusal, names.get(refusal.source())))).toList();
        }
    }

    /**
     * What each source is called in a row. A label is not a key: every unidentified source has one label whatever
     * its host, and a context source may carry an account's name. Sources that share a label get their source text,
     * so no two rows read alike (the bell keys a row by code, subject and action).
     */
    static Map<String, String> names(List<String> sources, UnaryOperator<String> labelOf) {
        Map<String, String> labels = new TreeMap<>();
        sources.forEach(source -> labels.put(source, labelOf.apply(source)));
        Map<String, String> names = new TreeMap<>();
        labels.forEach((source, label) -> {
            boolean isShared = labels.values().stream().filter(label::equals).count() > 1;
            names.put(source, isShared ? label + " (" + source.replace("|", ", ") + ")" : label);
        });
        return names;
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

    private static AttentionView lowRow(int lowPercent, LimitRow limit, String name) {
        return new AttentionView(LOW, AttentionView.Severity.WARNING, name + " · " + bucketName(limit.resource()),
                name + " has less than " + lowPercent + "% of its " + bucketName(limit.resource())
                        + " API requests left at its forge until " + AT.format(limit.resetAt())
                        + ". Reviews on this account may be refused until then.", DASHBOARD);
    }

    private static AttentionView limitedRow(RefusalRow refusal, String name) {
        String what = SECONDARY.equals(refusal.resource()) ? "a secondary limit"
                : "its " + bucketName(refusal.resource()) + " API limit";
        // A reset time is the same for every refusal of one window. A wait is counted from the newest refusal, so it
        // is not named: the row would change with each refused request.
        String when = refusal.resetAt() != null ? "It accepts requests again at " + AT.format(refusal.resetAt()) + "."
                : "The forge named no reset time; this warning goes when it stops refusing.";
        return new AttentionView(LIMITED, AttentionView.Severity.WARNING,
                name + " · " + bucketName(refusal.resource()),
                "The forge refused a request of " + name + " for " + what + ". " + when, DASHBOARD);
    }

    static String bucketName(String resource) {
        return switch (resource) {
            case REST -> "REST";
            case GRAPHQL -> "GraphQL";
            case SECONDARY -> "secondary limit";
            default -> resource;
        };
    }
}
