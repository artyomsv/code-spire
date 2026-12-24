package dev.codespire.orchestrator.work;

import dev.codespire.http.usage.ForgeApiSources;
import dev.codespire.orchestrator.provider.ProviderRegistry;
import dev.codespire.orchestrator.usage.ForgeApiHeadroom;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * When a source's scan stops and goes on later (artyomsv/code-spire#638). A scan is work that can wait, on an account that
 * reviews and items use too, so it has a request budget and it stops before the account runs out. It goes on at the same
 * page and the same ticket: a pass that needs more than one budget still reaches its last ticket. Only the scan stops;
 * the work of the items does not ask here.
 *
 * <p>Everything is in the source's row, so a restart keeps the budget and the wait. The row names the forge account they
 * were measured for: an account whose credential now belongs to another bot starts without them.
 */
@ApplicationScoped
class WorkScanWaits {
    /** Requests one source's scan may send per window: 1200 an hour, about a quarter of what a forge gives an account. */
    static final int REQUEST_BUDGET = 100;
    static final int BUDGET_WINDOW_MINUTES = 5;

    @Inject DataSource dataSource;
    @Inject ProviderRegistry providers;
    @Inject ForgeApiHeadroom headroom;

    /** Whether the scan of this source must not send a request now. Asked before each page and each ticket. */
    boolean waits(WorkSourceRegistry.Source source) {
        if (isPaused(source.id())) return true;
        Optional<Instant> low = lowUntil(source);
        low.ifPresent(reset -> rateLimited(source, reset));
        return low.isPresent();
    }

    /**
     * Whether a finished pass may send this many requests more. It pauses nothing when it may not, because the pass is done:
     * reads that nobody waits for are left to a later pass.
     */
    boolean hasRoomFor(WorkSourceRegistry.Source source, int requests) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT (scan_resume_at IS NULL OR scan_resume_at<=now())
                       AND CASE WHEN scan_spent_since>now()-make_interval(mins => ?) THEN scan_spent ELSE 0 END<=?
                  FROM work_source WHERE id=?
                """)) {
            ps.setInt(1, BUDGET_WINDOW_MINUTES); ps.setInt(2, REQUEST_BUDGET - requests); ps.setObject(3, source.id());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !rs.getBoolean(1)) return false;
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        return lowUntil(source).isEmpty();
    }

    private Optional<Instant> lowUntil(WorkSourceRegistry.Source source) {
        return providers.resolveById(source.accountId())
                .flatMap(account -> headroom.lowUntil(ForgeApiSources.scm(account.baseUrl(), account.botAccountId())));
    }

    /** Pauses first when the window's budget is spent, then says whether a pause still runs. */
    private boolean isPaused(UUID source) {
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("""
                    UPDATE work_source s SET scan_resume_at=NULL,scan_spent=0,scan_bot=NULL FROM scm_provider a
                     WHERE s.id=? AND a.id=s.account_id AND s.scan_bot<>a.bot_account_id
                    """)) {
                ps.setObject(1, source); ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("""
                    UPDATE work_source SET scan_resume_at=scan_spent_since+make_interval(mins => ?),scan_requested=true
                     WHERE id=? AND scan_spent>=? AND scan_spent_since>now()-make_interval(mins => ?)
                       AND (scan_resume_at IS NULL OR scan_resume_at<=now())
                    """)) {
                ps.setInt(1, BUDGET_WINDOW_MINUTES); ps.setObject(2, source);
                ps.setInt(3, REQUEST_BUDGET); ps.setInt(4, BUDGET_WINDOW_MINUTES);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT coalesce(scan_resume_at>now(),false) FROM work_source WHERE id=?")) {
                ps.setObject(1, source);
                try (ResultSet rs = ps.executeQuery()) { return rs.next() && rs.getBoolean(1); }
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** Counts requests the scan sent, answered or not. */
    void spent(UUID source, int requests) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE work_source s SET
                    scan_spent=CASE WHEN scan_spent_since>now()-make_interval(mins => ?) THEN scan_spent+? ELSE ? END,
                    scan_spent_since=CASE WHEN scan_spent_since>now()-make_interval(mins => ?) THEN scan_spent_since ELSE now() END,
                    scan_bot=(SELECT a.bot_account_id FROM scm_provider a WHERE a.id=s.account_id)
                 WHERE id=?
                """)) {
            ps.setInt(1, BUDGET_WINDOW_MINUTES); ps.setInt(2, requests); ps.setInt(3, requests);
            ps.setInt(4, BUDGET_WINDOW_MINUTES); ps.setObject(5, source);
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** The forge limits the account: the scan goes on where it stopped when the limit resets. Another account does not wait. */
    void rateLimited(WorkSourceRegistry.Source source, Instant retryAt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE work_source s SET scan_resume_at=?,scan_requested=true,health=?,checked_at=now(),scan_bot=a.bot_account_id
                  FROM scm_provider a WHERE s.id=? AND s.account_id=? AND a.id=s.account_id AND a.revision=?
                """)) {
            ps.setTimestamp(1, Timestamp.from(WorkRateWait.bounded(retryAt, Instant.now())));
            ps.setString(2, WorkRateWait.REASON);
            ps.setObject(3, source.id());
            ps.setObject(4, source.accountId());
            ps.setLong(5, source.version().account());
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }
}
