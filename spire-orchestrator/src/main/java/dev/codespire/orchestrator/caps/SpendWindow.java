package dev.codespire.orchestrator.caps;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

/**
 * What the deployment has already spent, as the spend gates see it: one read of the {@code llm_charge}
 * ledger over a rolling window.
 *
 * <p>The window is rolling rather than a fixed bucket because a fixed bucket's only advantage is
 * predictability and it is a false one — with charge timestamps available the earliest instant capacity
 * can return is computable, while the bucket keeps its boundary-gaming weakness (twice the limit across
 * two adjacent buckets) and buys nothing.
 */
@ApplicationScoped
public class SpendWindow {

    private static final Logger LOG = Logger.getLogger(SpendWindow.class);

    /**
     * Usage on both axes. Money is millicents, as everywhere else; {@code calls} counts distinct
     * {@code call_ref}s, so a review, its reconcile and each follow-up count separately.
     */
    public record Usage(long spentMillicents, int calls) {

        /** What a window with no charges reports. Deliberately NOT what a failed read reports. */
        static Usage none() {
            return new Usage(0L, 0);
        }
    }

    /**
     * A charge a subscription seat paid is not the deployment's spend, so neither axis counts it (operator decision
     * 2026-12-02: the caps bind API-paid work only). A seat's zero-cost calls once filled the call cap and refused
     * every seat review.
     *
     * <p>A seat charge is told apart by its PAYMENT: the pool member that paid is a {@code SUBSCRIPTION}, whatever
     * the row's pricing mode. That also covers a seat run cancelled before it reported usage, which was charged
     * {@code UNKNOWN} until 2026-12-02. Never by {@code UNMETERED}: an unmetered API provider (a self-hosted model)
     * charges zero too, and the call cap is exactly what bounds it (ADR-023). An erased seat keeps its row (V86), so
     * its past charges stay excluded. The ledger's own {@code paid_by = 'SUBSCRIPTION'} marks a seat charge too: a seat
     * run whose dispatch was re-armed is charged with no {@code credential_ref}, and is still a seat's (the rule the
     * dashboard uses). A charge with neither mark still counts: the uncertain case errs toward the cap.
     */
    private static final String NOT_A_SEAT = """
               AND c.paid_by IS DISTINCT FROM 'SUBSCRIPTION'
               AND NOT EXISTS (SELECT 1 FROM harness_credential h
                                WHERE h.id::text = c.credential_ref AND h.auth_mode = 'SUBSCRIPTION')
            """;

    /**
     * The half of {@link #NOT_A_SEAT} the ledger answers alone: the fallback when {@code harness_credential} cannot be
     * read. A charge the ledger marks as a seat's is still no API call; only the pool member lookup is lost.
     */
    private static final String NOT_A_LEDGER_SEAT = """
               AND c.paid_by IS DISTINCT FROM 'SUBSCRIPTION'
            """;

    /**
     * Deliberately NO {@code archived_at} filter. Ten ledger reads beside this one have one, and every
     * one of them is right to: they answer "what does this review's page show", and a purged review has
     * no page. This one answers "what has already been spent", and money spent is not un-spent by a row
     * being tidied away — a filter here would make archiving, and later purging, a way to hand budget
     * back, so anyone who can clear a review can defeat the cap.
     *
     * <p>Two axes, because ADR-023 established that a money-denominated cap is inert by design on an
     * {@code UNMETERED} deployment where every charge is an asserted zero. The pair also closes the
     * ADR-023 hole exactly: an {@code UNKNOWN}-priced row carries a NULL cost that {@code SUM} skips,
     * and the call count catches it anyway.
     */
    private static final String USAGE_SINCE = """
            SELECT COALESCE(SUM(c.cost_millicents), 0) AS spent,
                   COUNT(DISTINCT c.call_ref)          AS calls
              FROM llm_charge c
             WHERE c.priced_at >= ?
            """;

    /** The earliest charge in the window; {@link #NOT_A_SEAT} is appended unless the seat read failed. */
    private static final String OLDEST_SINCE = """
            SELECT MIN(c.priced_at) AS oldest FROM llm_charge c WHERE c.priced_at >= ?
            """;

    /** Exactly the rows {@link #NOT_A_SEAT} drops: with it, a seat count and an API count partition the window. */
    private static final String SEAT_CALLS_SINCE = """
            SELECT COUNT(DISTINCT c.call_ref) AS calls
              FROM llm_charge c
             WHERE c.priced_at >= ?
               AND (c.paid_by = 'SUBSCRIPTION'
                    OR EXISTS (SELECT 1 FROM harness_credential h
                                WHERE h.id::text = c.credential_ref AND h.auth_mode = 'SUBSCRIPTION'))
            """;

    /** The gate's own rows, narrowed to the ones with no price: a cap's money axis cannot see these. */
    private static final String UNKNOWN_COST_CALLS = """
            SELECT COUNT(DISTINCT c.call_ref) AS calls
              FROM llm_charge c
             WHERE c.priced_at >= ? AND c.pricing_mode = 'UNKNOWN'
            """ + NOT_A_SEAT;

    @Inject
    DataSource dataSource;

    /** Calls a subscription seat paid since {@code from}; EMPTY when the read failed, never 0. */
    public Optional<Integer> seatCallsSince(Instant from) {
        return count(SEAT_CALLS_SINCE, from);
    }

    /** API-paid calls since {@code from} whose cost is unknown; EMPTY when the read failed, never 0. */
    public Optional<Integer> unknownCostApiCallsSince(Instant from) {
        return count(UNKNOWN_COST_CALLS, from);
    }

    private Optional<Integer> count(String sql, Instant from) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(from));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getInt("calls")) : Optional.empty();
            }
        } catch (SQLException e) {
            LOG.errorf(e, "Could not count calls since %s", from);
            return Optional.empty();
        }
    }

    /**
     * Deployment-wide usage since {@code from}, or EMPTY when the ledger could not be read.
     *
     * <p>The caller still fails open — a cap that refuses every review because its own query failed is
     * worse than a cap that misses a window: the first is an outage that looks like policy, the second
     * is a bounded overshoot. What must not happen is failing open <em>silently</em>. Answering
     * {@code Usage(0, 0)} on a failure made "the ledger is unreadable" indistinguishable from "nothing
     * has been spent", so the attention panel — whose whole contract is that every row is a condition
     * true right now — reported health while the cap was enforcing nothing. The realistic trigger is not
     * a total outage (nothing works then anyway) but connection-pool exhaustion under load, i.e. the
     * exact burst the cap exists to bound.
     *
     * <p>The fault is logged here as well, and the ledger write path shares this connection pool, so an
     * outage this read hits is already being reported by the writer.
     *
     * <p><b>The seat exclusion fails toward enforcement.</b> It reads {@code harness_credential}, which the read
     * before 2026-12-02 did not. If that read fails while the ledger alone is readable (a missing grant on the one
     * relation), failing open would let API-paid work pass both caps; so the read falls back to counting every
     * charge the ledger does not itself mark as a seat's ({@link #NOT_A_LEDGER_SEAT}), and says so. Only a ledger
     * that cannot be read at all is reported empty.
     */
    public Optional<Usage> since(Instant from) {
        try {
            return Optional.of(usage(USAGE_SINCE + NOT_A_SEAT, from));
        } catch (SQLException seatAware) {
            LOG.warnf("Could not read spend without seat charges (%s); counting every charge the ledger does not "
                    + "mark as a seat's, so the caps still enforce", seatAware.getClass().getSimpleName());
        }
        try {
            return Optional.of(usage(USAGE_SINCE + NOT_A_LEDGER_SEAT, from));
        } catch (SQLException e) {
            LOG.errorf(e, "Could not read spend since %s — allowing the review rather than refusing it",
                    from);
            return Optional.empty();
        }
    }

    private Usage usage(String sql, Instant from) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(from));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Usage(rs.getLong("spent"), rs.getInt("calls")) : Usage.none();
            }
        }
    }

    /**
     * The earliest charge counted since {@code from}, or empty when the window holds nothing (or the
     * read failed). This is the concrete advantage a rolling window has over a fixed bucket:
     * {@code oldestChargeAt + window length} is the earliest instant ANY capacity can return, since that
     * charge is the next one to age out and usage cannot drop until it does.
     *
     * <p>A lower bound, not the instant the cap clears — ageing one charge out restores enough capacity
     * only when usage exceeds the cap by no more than that charge's own contribution. Callers must word
     * it as a bound; {@code AttentionQueries.recoveryClause} carries the reasoning.
     *
     * <p>No {@code archived_at} filter, for the same reason {@link #since} has none — a purged review's
     * money still occupied the window while it was live, and the instant capacity returns does not
     * change because the row was tidied away.
     */
    public Optional<Instant> oldestChargeAt(Instant from) {
        // The same rows the usage counts: a seat's charge never held capacity, so it is not what capacity waits on.
        // On a failed seat read it falls back as since() does, so the bound matches the figure the gate judged on.
        try {
            return oldest(OLDEST_SINCE + NOT_A_SEAT, from);
        } catch (SQLException seatAware) {
            LOG.warnf("Could not read the oldest charge without seat charges (%s); reading every charge the ledger "
                    + "does not mark as a seat's", seatAware.getClass().getSimpleName());
        }
        try {
            return oldest(OLDEST_SINCE + NOT_A_LEDGER_SEAT, from);
        } catch (SQLException e) {
            LOG.errorf(e, "Could not read the oldest charge since %s", from);
            return Optional.empty();
        }
    }

    private Optional<Instant> oldest(String sql, Instant from) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(from));
            try (ResultSet rs = ps.executeQuery()) {
                Timestamp oldest = rs.next() ? rs.getTimestamp("oldest") : null;
                return oldest == null ? Optional.empty() : Optional.of(oldest.toInstant());
            }
        }
    }
}
