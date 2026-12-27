package dev.codespire.orchestrator.work;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import javax.sql.DataSource;

/**
 * Why a generation of an item is not prepared or drafted yet, and when the next try is due. {@link WorkPreparationSweep}
 * and {@link WorkDraftSweep} write it, and the screens show it beside the item.
 */
@ApplicationScoped
public class WorkPreparationAttempts {
    /** Bounded backoff. A repository whose model has no rate is not fixed by asking again in a second. */
    private static final Duration FIRST_BACKOFF = Duration.ofSeconds(30), MAX_BACKOFF = Duration.ofMinutes(30);

    /**
     * The flat wait for a refusal that a LOCAL check settles.
     *
     * <p>These attempts stop before any remote call: no build setup, a switched-off model, an unpriced
     * token type. Retrying one costs a single database read, so the exponential backoff would buy
     * nothing and cost the operator up to half an hour of waiting after repairing exactly what the
     * screen told them to repair. Refusals that cost a forge or tracker call keep the exponential one.
     */
    private static final Duration LOCAL_BACKOFF = Duration.ofSeconds(60);

    @Inject DataSource dataSource;

    /**
     * A remote read that did not answer.
     *
     * @param generation the generation the attempt began in
     * @param expectedRevision the revision the attempt began at
     * @param reason what to record when it counts as a try
     * @param retryAt when the tracker or the forge answers again, or null when no rate limit refused the read
     */
    record Unanswered(long generation, long expectedRevision, String reason, Instant retryAt) {}

    /**
     * Records a read that did not answer. A rate limit waits for its reset and is not a try, up to
     * {@value WorkRateWait#MAX_WAITS} waits in a row; after them it is one like any other failure, so a limit that
     * never ends is still shown and backed off.
     *
     * @return the reason to show
     */
    String recordUnanswered(String id, Unanswered read) {
        if (read.retryAt() != null && recordWait(id, read)) return WorkRateWait.REASON;
        recordTry(id, read);
        return read.reason();
    }

    /** False when the waits are used up, or when the item moved on, which {@link #record} then leaves alone too. */
    private boolean recordWait(String id, Unanswered read) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_item_preparation_attempt(work_item_id,generation,reason,retry_after,attempts,waits)
                SELECT ?,?,?,?::timestamptz,0,1
                 WHERE (SELECT count(*) FROM event_log WHERE stream_id=?) = ?
                ON CONFLICT (work_item_id,generation) DO UPDATE
                   SET reason=excluded.reason, retry_after=excluded.retry_after, last_at=now(),
                       waits=work_item_preparation_attempt.waits+1
                 WHERE work_item_preparation_attempt.waits < ?
                """)) {
            ps.setString(1, id); ps.setLong(2, read.generation()); ps.setString(3, WorkRateWait.REASON);
            ps.setTimestamp(4, Timestamp.from(WorkRateWait.bounded(read.retryAt(), Instant.now())));
            ps.setString(5, id); ps.setLong(6, read.expectedRevision());
            ps.setInt(7, WorkRateWait.MAX_WAITS);
            return ps.executeUpdate() == 1;
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /**
     * Records why this generation is still unprepared, and when to try again.
     *
     * <p>The generation is the one the attempt BEGAN in. Re-reading it here would let a slow attempt
     * impose its obsolete reason and backoff on a generation that was re-admitted while it ran.
     */
    void record(String id, long generation, long expectedRevision, String reason) {
        recordTry(id, new Unanswered(generation, expectedRevision, reason, null));
    }

    /**
     * A counted try. Its {@code retryAt} says that a rate limit caused it, after the waits for one were used up. The next
     * try is then due at the later of the backoff and the reset: an earlier one would be refused too.
     */
    private void recordTry(String id, Unanswered read) {
        // The WHERE is the whole point, and it guards BOTH branches: when the item has moved on, the
        // SELECT yields no row, no insert is attempted, and no conflict update runs either.
        //
        // Without it a slow attempt could write its failure onto an item somebody had meanwhile
        // prepared by hand. That item no longer matches the sweep's trigger, so nothing would ever
        // revisit and clear the sentence — and the list shows preparation health in preference to the
        // workflow's own reason, so the screen would say the factory could not prepare a task whose
        // plan gate was open in front of the operator. Excluding one reason string closed the race
        // that was easy to see; this closes the shape.
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_item_preparation_attempt(work_item_id,generation,reason,retry_after)
                SELECT ?,?,?,GREATEST(now()+?::interval, ?::timestamptz)
                 WHERE (SELECT count(*) FROM event_log WHERE stream_id=?) = ?
                ON CONFLICT (work_item_id,generation) DO UPDATE
                   SET reason=excluded.reason, attempts=work_item_preparation_attempt.attempts+1,
                       waits=CASE WHEN ? THEN work_item_preparation_attempt.waits ELSE 0 END,
                       last_at=now(), retry_after=GREATEST(excluded.retry_after, now()+(LEAST(?::bigint,
                           ?::bigint*POWER(2,LEAST(work_item_preparation_attempt.attempts,10))))*interval '1 second')
                """)) {
            boolean local = BuildSetupChecks.settledLocally(read.reason());
            long first = local ? LOCAL_BACKOFF.toSeconds() : FIRST_BACKOFF.toSeconds();
            long cap = local ? LOCAL_BACKOFF.toSeconds() : MAX_BACKOFF.toSeconds();
            ps.setString(1, id); ps.setLong(2, read.generation()); ps.setString(3, read.reason());
            ps.setString(4, first + " seconds");
            // GREATEST leaves a null out, so a failure that no rate limit caused has the backoff alone.
            ps.setTimestamp(5, read.retryAt() == null ? null : Timestamp.from(WorkRateWait.bounded(read.retryAt(), Instant.now())));
            ps.setString(6, id); ps.setLong(7, read.expectedRevision());
            // The waits are counted in a row: only a try that no rate limit caused starts them again.
            ps.setBoolean(8, read.retryAt() != null);
            ps.setLong(9, cap);
            ps.setLong(10, first);
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** A prepared generation has nothing left to report. */
    void clear(String id, long generation) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM work_item_preparation_attempt WHERE work_item_id=? AND generation=?")) {
            ps.setString(1, id); ps.setLong(2, generation); ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** What the screens show beside an item that the system has not managed to prepare. */
    public record Health(String reason, int attempts, Instant lastAt, Instant retryAfter) {}
}
