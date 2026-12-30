package dev.codespire.orchestrator.work;

import dev.codespire.worksource.TicketTitle;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkSourceException;
import dev.codespire.worksource.WorkSourceType;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Reads a few tickets again that a finished scan pass did not return (artyomsv/code-spire#643, ADR-043). A tracker says nothing
 * about a ticket that it leaves out of its list, for example a GitLab issue made confidential, so only a read of that ticket
 * shows whether the account may still see its title. {@link WorkTitleAccess} hides the title, and the labels with it, when that
 * read is refused.
 *
 * <p>The ticket that was checked longest ago is first, so every item has its turn, and one that
 * was never checked goes before them. So an item that ended before titles were kept gets its title, although its ticket is
 * closed and no list names it. Only an item with no title that the lists leave out has no turn. A hidden title has its turn too: after a
 * refusal of the whole source, or a new token, this is what brings back the title of a ticket that no list names. A pass that
 * asks for changes does not return the unchanged tickets, so they have a turn too; after a full pass the ones it left out are
 * first again. Only titles and labels are written: no decision and no event.
 *
 * <p>The reads are part of the scan's request budget (artyomsv/code-spire#638), and the scan leaves room for one round of them.
 * One long label history can still use that room, and a long pass may not end for many windows. So a round that had no room, or
 * whose pass did not end normally, goes before a scan when a new window begins, or when the last round is a window's length
 * ago: a window can also begin in the middle of a scan, and then no scan sees its start. There are no reads while the source waits or its
 * account runs low, and a rate limit makes the next pass wait for its reset.
 */
@ApplicationScoped
class WorkTitleRecheck {
    private static final Logger LOG = Logger.getLogger(WorkTitleRecheck.class);
    static final int TICKETS_PER_PASS = 3;
    private static final long ROUND_NANOS = TimeUnit.SECONDS.toNanos(20);
    private static final String PASS_ENDED = "SELECT 1 FROM work_source"
            + " WHERE id = ? AND scan_batch IS NULL AND scan_cursor IS NULL AND health = 'healthy'";
    // A round during a long pass must not put the first pages back in line when the pass ends.
    private static final String LINE = """
            SELECT w.id,w.issue_id,w.issue_key,w.tracker_url FROM work_item w JOIN work_source s ON s.id=w.source_id
             WHERE w.source_id=? AND (w.title IS NOT NULL OR NOT w.left_out)
               AND (w.title_checked_at IS NULL OR w.title_checked_at <= least(?::timestamptz,
                    CASE WHEN ? THEN s.scan_last_pass_started_at ELSE s.scan_pass_started_at END))
               AND NOT EXISTS (SELECT 1 FROM work_scan_seen seen WHERE seen.source_id=w.source_id AND seen.issue_id=w.issue_id)
               AND (s.scan_pass_started_at IS NULL OR s.scan_pass_since IS NOT NULL
                    OR s.health='scan_unavailable' OR (s.scan_batch IS NOT NULL AND s.scan_next_cursor IS NULL)
                    OR w.left_out OR w.workflow_status IN ('completed','retired','not_eligible'))
             ORDER BY w.title_checked_at NULLS FIRST,w.id LIMIT ?
            """;

    @Inject
    DataSource dataSource;
    @Inject
    WorkSourceRegistry sources;
    @Inject
    WorkItemTitles titles;
    @Inject
    WorkScanWaits waits;

    /**
     * When the last round of each source ended, by the database's clock. In memory: the first pass after a start only sets it,
     * because nothing tells then which tickets that pass returned.
     */
    private final Map<UUID, Timestamp> lastRound = new ConcurrentHashMap<>();
    /** From when each source waits for a round: the end of the last one, or the first scan after a start. By the database's clock. */
    final Map<UUID, Timestamp> waitsSince = new ConcurrentHashMap<>();
    /** The sources whose last round had no room. */
    private final Set<UUID> skipped = ConcurrentHashMap.newKeySet();

    private record Kept(String id, WorkIssueLocation issue) {
    }

    /** @param value null when there was no answer; {@code retryAt} is then the end of a rate limit, or null */
    private record Answer<T>(T value, Instant retryAt) {
    }

    private enum Round { BEFORE_SCAN, AFTER_PASS }

    /** Called after each scan that did not fail; it does something only when that scan ended its pass. Never fails the scan. */
    void afterScan(UUID sourceId) {
        try {
            if (passEnded(sourceId)) round(sourceId, Round.AFTER_PASS);
        } catch (SQLException | RuntimeException failure) {
            LOG.warnf(failure, "Ticket titles of work source %s were not checked", sourceId);
        }
    }

    /**
     * Called before each scan that may send requests. Never fails the scan.
     *
     * @return whether a round was due, so the caller asks again whether the source waits
     */
    boolean beforeScan(UUID sourceId) {
        try {
            boolean overdue = isOverdue(sourceId);
            if (!skipped.contains(sourceId) && passEnded(sourceId)) return false;
            if (!overdue && !waits.startsWindow(sourceId)) return false;
            round(sourceId, Round.BEFORE_SCAN);
        } catch (SQLException | RuntimeException failure) {
            LOG.warnf(failure, "Ticket titles of work source %s were not checked", sourceId);
        }
        return true;
    }

    private boolean isOverdue(UUID sourceId) throws SQLException {
        Timestamp now = databaseTime();
        Timestamp since = waitsSince.putIfAbsent(sourceId, now);
        return since != null && !now.toInstant().isBefore(since.toInstant().plus(WorkScanWaits.BUDGET_WINDOW_MINUTES, ChronoUnit.MINUTES));
    }

    private void round(UUID sourceId, Round round) throws SQLException {
        WorkSourceRegistry.Source source = sources.get(sourceId).orElseThrow();
        Timestamp previous = lastRound.get(sourceId);
        List<Kept> line = previous == null ? List.of() : line(source, previous, round);
        // The round before stays the last one, so the next round takes the same tickets.
        if (!line.isEmpty() && !waits.hasRoomFor(source, mostRequests(source.type(), line.size()))) {
            skipped.add(sourceId);
            return;
        }
        if (!line.isEmpty()) readAgain(source, line);
        if (Thread.currentThread().isInterrupted()) return;
        Timestamp ended = databaseTime();
        lastRound.put(sourceId, ended);
        waitsSince.put(sourceId, ended);
        skipped.remove(sourceId);
    }

    private boolean passEnded(UUID source) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(PASS_ENDED)) {
            ps.setObject(1, source);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private Timestamp databaseTime() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT clock_timestamp()");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getTimestamp(1);
        }
    }

    private List<Kept> line(WorkSourceRegistry.Source source, Timestamp previous, Round round) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(LINE)) {
            ps.setObject(1, source.id());
            ps.setTimestamp(2, previous);
            ps.setBoolean(3, round == Round.AFTER_PASS);
            ps.setInt(4, TICKETS_PER_PASS);
            try (ResultSet rs = ps.executeQuery()) {
                List<Kept> line = new ArrayList<>();
                while (rs.next()) line.add(kept(source, rs));
                if (!line.isEmpty() && round == Round.BEFORE_SCAN) prioritizePending(c, source.id(), line);
                return line;
            }
        }
    }

    /** Let the queued fetch check access too. Keep its delivery id and its failure count. */
    private static void prioritizePending(Connection c, UUID source, List<Kept> line) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_scan_candidate SET title_due=title_due OR (closure_only AND failures=0 AND EXISTS (
                        SELECT 1 FROM work_scan_candidate p WHERE p.source_id=work_scan_candidate.source_id AND NOT p.closure_only))
                 WHERE source_id=? AND issue_id=ANY(?) RETURNING issue_id
                """)) {
            ps.setObject(1, source);
            ps.setArray(2, c.createArrayOf("text", line.stream().map(k -> k.issue().ref().issueId()).toArray()));
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    String issue = rows.getString(1);
                    line.removeIf(k -> k.issue().ref().issueId().equals(issue));
                }
            }
        }
    }

    private static Kept kept(WorkSourceRegistry.Source source, ResultSet rs) throws SQLException {
        WorkIssueRef ref = new WorkIssueRef(source.type(), source.origin(), source.projectId(), rs.getString("issue_id"));
        return new Kept(rs.getString("id"), new WorkIssueLocation(ref, rs.getString("issue_key"), URI.create(rs.getString("tracker_url"))));
    }

    /** A client, each ticket, and the list that {@link WorkTitleAccess} asks for once after a refused ticket. */
    static int mostRequests(WorkSourceType type, int tickets) {
        return type.requestsToOpen() + tickets + 1;
    }

    /**
     * Ends at the first answer that is neither the ticket nor a refusal of it. That ticket goes to the end too, or one that
     * always fails would keep the others from their turn. A read is counted before it is sent, so one with no answer counts too.
     */
    private void readAgain(WorkSourceRegistry.Source source, List<Kept> line) throws SQLException {
        long deadline = System.nanoTime() + ROUND_NANOS;
        waits.spent(source.id(), source.type().requestsToOpen());
        Answer<WorkSource> opened = answer(deadline, () -> sources.client(source));
        WorkSource tracker = opened.value();
        boolean answered = tracker != null;
        Instant retryAt = opened.retryAt();
        for (int next = 0; answered && next < line.size(); next++) {
            Kept kept = line.get(next);
            boolean listAsked = WorkTitleAccess.hasAskedTheList(tracker);
            waits.spent(source.id(), 1);
            Answer<WorkSource.Fetch> answer = answer(deadline, () -> tracker.fetch(kept.issue()));
            if (!listAsked && WorkTitleAccess.hasAskedTheList(tracker)) waits.spent(source.id(), 1);
            if (Thread.currentThread().isInterrupted()) return;
            WorkSource.Fetch read = answer.value();
            retryAt = read instanceof WorkSource.Fetch.Unavailable unavailable ? unavailable.retryAt() : answer.retryAt();
            answered = read instanceof WorkSource.Fetch.Found || read != null && read.accessLost();
            if (read instanceof WorkSource.Fetch.Found found) keep(source, kept.id(), found.ticket().observedTitle().labelled(found.ticket().currentLabels()));
            else if (!answered) moveToTheEnd(kept.id());
        }
        // The reason stays out of the log, because it may quote the tracker.
        if (!answered) LOG.infof("The check of ticket titles of work source %s stopped early: the tracker gave no usable answer", source.id());
        if (retryAt != null) waits.rateLimited(source, retryAt);
    }

    /** What the tracker answers before the deadline. */
    private static <T> Answer<T> answer(long deadline, Callable<T> read) {
        FutureTask<T> task = new FutureTask<>(read);
        Thread.ofVirtual().start(task);
        try {
            return new Answer<>(task.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS), null);
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
            return new Answer<>(null, null);
        } catch (ExecutionException failed) {
            return new Answer<>(null, WorkSourceException.retryAtOf(failed.getCause()));
        } catch (TimeoutException unanswered) {
            return new Answer<>(null, null);
        } finally {
            task.cancel(true);
        }
    }

    /** Under the source's lock, as {@link WorkItemTitles} asks: the account that read the ticket must still be the present one. */
    private void keep(WorkSourceRegistry.Source source, String id, TicketTitle title) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkSourceRegistry.Source current = sources.get(c, source.id(), true).orElse(null);
                if (current == null || !current.enabled() || !current.version().equals(source.version())
                        || !current.accountId().equals(source.accountId())) return;
                titles.refresh(c, id, title);
            } catch (SQLException failure) {
                throw WorkSourceRegistry.database(failure);
            }
        });
    }

    private void moveToTheEnd(String id) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            titles.checked(c, List.of(id));
        }
    }
}
