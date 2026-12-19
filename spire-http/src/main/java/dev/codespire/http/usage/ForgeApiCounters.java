package dev.codespire.http.usage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One service instance's forge API counts since the last drain. Every method is synchronized: a call adds a few map
 * operations to a network request, so one lock is never the slow part.
 */
public final class ForgeApiCounters implements ForgeApiObserver {

    /** The most distinct request types one window keeps; the rest are counted as {@link #OTHER}. */
    public static final int MAX_TYPES = 200;
    public static final String OTHER = "other";
    /** The bucket of a refusal that named none, or whose bucket still had requests left: a secondary limit. */
    public static final String UNKNOWN_RESOURCE = "unknown";

    private record TypeKey(String source, String method, String pathTemplate, String statusClass) {
    }

    private record BucketKey(String source, String resource) {
    }

    private static final class Tally {
        private long calls;
        private long limitedCalls;
    }

    private final Map<TypeKey, Tally> tallies = new LinkedHashMap<>();
    private final Map<BucketKey, LimitSnapshot> limits = new LinkedHashMap<>();
    private final Map<BucketKey, ForgeApiWindow.Refusal> refusals = new LinkedHashMap<>();
    private Instant windowStart;

    public ForgeApiCounters() {
        this(Instant.now());
    }

    public ForgeApiCounters(Instant start) {
        this.windowStart = start;
    }

    @Override
    public synchronized void observed(ForgeApiCall call) {
        add(new TypeKey(call.source(), call.method(), call.pathTemplate(), statusClass(call.status())), 1,
                call.limited() ? 1 : 0);
        if (call.snapshot() != null) {
            keepNewest(call.source(), call.snapshot());
        }
        if (call.limited()) {
            keepNewest(refusalOf(call));
        }
    }

    /** Everything counted since the last drain; the counters start again from {@code now}. */
    public synchronized ForgeApiWindow drain(Instant now) {
        List<ForgeApiWindow.Count> counts = new ArrayList<>();
        tallies.forEach((key, tally) -> counts.add(new ForgeApiWindow.Count(key.source(), key.method(),
                key.pathTemplate(), key.statusClass(), tally.calls, tally.limitedCalls)));
        List<ForgeApiWindow.Limit> snapshots = new ArrayList<>();
        limits.forEach((key, snapshot) -> snapshots.add(new ForgeApiWindow.Limit(key.source(), snapshot)));
        ForgeApiWindow window = new ForgeApiWindow(windowStart, now, counts, snapshots,
                new ArrayList<>(refusals.values()));
        tallies.clear();
        limits.clear();
        refusals.clear();
        windowStart = now;
        return window;
    }

    /** Adds a window back after its publish failed, so the next drain carries it. */
    public synchronized void restore(ForgeApiWindow window) {
        for (ForgeApiWindow.Count count : window.counts()) {
            add(new TypeKey(count.source(), count.method(), count.pathTemplate(), count.statusClass()),
                    count.calls(), count.limitedCalls());
        }
        window.limits().forEach(limit -> keepNewest(limit.source(), limit.snapshot()));
        window.refusals().forEach(this::keepNewest);
        if (window.start().isBefore(windowStart)) {
            windowStart = window.start();
        }
    }

    static String statusClass(int status) {
        return status < 100 || status > 599 ? "none" : (status / 100) + "xx";
    }

    private void add(TypeKey key, long calls, long limitedCalls) {
        TypeKey kept = tallies.containsKey(key) || tallies.size() < MAX_TYPES ? key
                : new TypeKey(key.source(), key.method(), OTHER, key.statusClass());
        Tally tally = tallies.computeIfAbsent(kept, unused -> new Tally());
        tally.calls += calls;
        tally.limitedCalls += limitedCalls;
    }

    /** An unidentified source may be several accounts: their snapshots would mix into one wrong bar. */
    private void keepNewest(String source, LimitSnapshot snapshot) {
        if (ForgeApiSources.isUnidentified(source)) {
            return;
        }
        limits.merge(new BucketKey(source, snapshot.resource()), snapshot,
                (held, next) -> next.observedAt().isAfter(held.observedAt()) ? next : held);
    }

    private void keepNewest(ForgeApiWindow.Refusal refusal) {
        refusals.merge(new BucketKey(refusal.source(), refusal.resource()), refusal,
                (held, next) -> next.refusedAt().isAfter(held.refusedAt()) ? next : held);
    }

    /** A primary limit names its spent bucket and that bucket's reset; anything else is a secondary limit. */
    private static ForgeApiWindow.Refusal refusalOf(ForgeApiCall call) {
        LimitSnapshot snapshot = call.snapshot();
        boolean spent = snapshot != null && snapshot.remaining() == 0;
        return new ForgeApiWindow.Refusal(call.source(), spent ? snapshot.resource() : UNKNOWN_RESOURCE, call.at(),
                call.retryAfterSeconds(), spent ? snapshot.resetAt() : null);
    }
}
