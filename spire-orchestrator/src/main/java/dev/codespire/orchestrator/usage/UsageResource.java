package dev.codespire.orchestrator.usage;

import dev.codespire.orchestrator.caps.CapPolicy;
import dev.codespire.orchestrator.caps.SpendWindow;
import dev.codespire.orchestrator.factory.HarnessCredentialPool;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Caps, what has been spent against them, and what every seat reports, in one read.
 *
 * <p>A null is "could not be read" or "not set", never zero: a screen that showed 0 for an unreadable ledger
 * would read as an idle deployment. The answer holds no key, no sign-in file and no account reference. The seat's
 * state is not computed here; the dashboard derives it from the fields below with one shared rule.
 */
@Path("/api/usage")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"spire-viewer", "spire-admin"})
public class UsageResource {

    /** A used figure against its cap; {@code used} is null when unreadable and {@code cap} when unset. */
    public record Axis<T>(T used, T cap) {
    }

    public record Caps(long windowMinutes, boolean ledgerReadable, Axis<Integer> calls, Axis<Long> spendMillicents,
                       Instant returnsNotBefore) {
    }

    public record Api(Long millicents, Integer calls, Integer unknownCostCalls) {
    }

    public record Seats(Integer calls) {
    }

    public record Spend(Api api, Seats seats) {
    }

    public record Report(Instant observedAt, Map<String, Double> numbers) {
    }

    public record Seat(UUID id, String label, String harness, boolean enabled, boolean identified,
                       Instant restingUntil, Instant rejectedAt, Instant lastUsedAt, Report usage) {
    }

    public record Usage(Instant asOf, Caps caps, Spend spend, List<Seat> seats) {
    }

    @Inject
    SpendWindow window;

    @Inject
    CapPolicy policy;

    @Inject
    HarnessCredentialPool pool;

    @GET
    public Usage read() {
        Instant now = Instant.now();
        Duration length = policy.window();
        Instant from = now.minus(length);
        Optional<SpendWindow.Usage> used = window.since(from);
        Spend spend = new Spend(
                new Api(used.map(SpendWindow.Usage::spentMillicents).orElse(null),
                        used.map(SpendWindow.Usage::calls).orElse(null),
                        window.unknownCostApiCallsSince(from).orElse(null)),
                new Seats(window.seatCallsSince(from).orElse(null)));
        List<Seat> seats = pool.seatUsage().stream().map(UsageResource::seat).toList();
        return new Usage(now, caps(used, from, length), spend, seats);
    }

    private Caps caps(Optional<SpendWindow.Usage> used, Instant from, Duration length) {
        OptionalInt callCap = policy.callCap();
        OptionalLong spendCap = policy.spendCapMillicents();
        Integer calls = used.map(SpendWindow.Usage::calls).orElse(null);
        Long spent = used.map(SpendWindow.Usage::spentMillicents).orElse(null);
        boolean reached = (calls != null && callCap.isPresent() && calls >= callCap.getAsInt())
                || (spent != null && spendCap.isPresent() && spent >= spendCap.getAsLong());
        Instant returns = reached ? window.oldestChargeAt(from).map(oldest -> oldest.plus(length)).orElse(null) : null;
        return new Caps(length.toMinutes(), used.isPresent(),
                new Axis<>(calls, callCap.isPresent() ? callCap.getAsInt() : null),
                new Axis<>(spent, spendCap.isPresent() ? spendCap.getAsLong() : null), returns);
    }

    private static Seat seat(HarnessCredentialPool.SeatUsage s) {
        Report report = s.usageObservedAt() == null ? null : new Report(s.usageObservedAt(), s.usageNumbers());
        return new Seat(s.id(), s.label(), s.type(), s.enabled(), s.identified(), s.rateLimitedUntil(),
                s.rejectedAt(), s.lastUsedAt(), report);
    }
}
