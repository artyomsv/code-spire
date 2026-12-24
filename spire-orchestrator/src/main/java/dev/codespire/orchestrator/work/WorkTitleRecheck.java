package dev.codespire.orchestrator.work;

import dev.codespire.worksource.TicketTitle;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSource;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * shows whether the account may still see its title. {@link WorkTitleAccess} hides the title when that read is refused.
 *
 * <p>The ticket that was checked longest ago is first, so every shown title has its turn. Only titles are written: no
 * decision, no event and no health of the source.
 */
@ApplicationScoped
class WorkTitleRecheck {
    private static final Logger LOG = Logger.getLogger(WorkTitleRecheck.class);
    static final int TICKETS_PER_PASS = 3;
    private static final long ROUND_NANOS = TimeUnit.SECONDS.toNanos(20);
    private static final String PASS_ENDED = "SELECT 1 FROM work_source"
            + " WHERE id = ? AND scan_batch IS NULL AND scan_cursor IS NULL AND health = 'healthy'";
    /** A ticket checked after the previous round was returned by this pass, or read by something else since. */
    private static final String LINE = "SELECT w.id, w.issue_id, w.issue_key, w.tracker_url" + WorkItemTitles.FROM
            + " WHERE w.source_id = ? AND w.title IS NOT NULL AND (w.title_checked_at IS NULL OR w.title_checked_at <= ?) AND "
            + WorkItemTitles.SHOWN + " ORDER BY w.title_checked_at NULLS FIRST, w.id LIMIT " + TICKETS_PER_PASS;

    @Inject
    DataSource dataSource;
    @Inject
    WorkSourceRegistry sources;
    @Inject
    WorkItemTitles titles;

    /**
     * When the last round of each source ended, by the database's clock. In memory: the first pass after a start only sets it,
     * because nothing tells then which tickets that pass returned.
     */
    private final Map<UUID, Timestamp> lastRound = new ConcurrentHashMap<>();

    private record Kept(String id, WorkIssueLocation issue) {
    }

    /** Called after each scan that did not fail; it does something only when that scan ended its pass. Never fails the scan. */
    void afterScan(UUID sourceId) {
        try {
            if (!passEnded(sourceId)) return;
            WorkSourceRegistry.Source source = sources.get(sourceId).orElseThrow();
            Timestamp previous = lastRound.get(sourceId);
            List<Kept> line = previous == null ? List.of() : line(source, previous);
            if (!line.isEmpty()) readAgain(source, line);
            if (Thread.currentThread().isInterrupted()) return;
            lastRound.put(sourceId, databaseTime());
        } catch (SQLException | RuntimeException failure) {
            LOG.warnf(failure, "Ticket titles of work source %s were not checked", sourceId);
        }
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

    private List<Kept> line(WorkSourceRegistry.Source source, Timestamp previous) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(LINE)) {
            ps.setObject(1, source.id());
            ps.setTimestamp(2, previous);
            try (ResultSet rs = ps.executeQuery()) {
                List<Kept> line = new ArrayList<>();
                while (rs.next()) line.add(kept(source, rs));
                return line;
            }
        }
    }

    private static Kept kept(WorkSourceRegistry.Source source, ResultSet rs) throws SQLException {
        WorkIssueRef ref = new WorkIssueRef(source.type(), source.origin(), source.projectId(), rs.getString("issue_id"));
        return new Kept(rs.getString("id"), new WorkIssueLocation(ref, rs.getString("issue_key"), URI.create(rs.getString("tracker_url"))));
    }

    /**
     * Ends at the first answer that is neither the ticket nor a refusal of it. The adapters do not say which of those is a
     * rate limit, so each of them counts as one. That ticket goes to the end too, or one that always fails would keep
     * the others from their turn.
     */
    private void readAgain(WorkSourceRegistry.Source source, List<Kept> line) throws SQLException {
        long deadline = System.nanoTime() + ROUND_NANOS;
        WorkSource tracker = answer(deadline, () -> sources.client(source));
        boolean answered = tracker != null;
        for (int next = 0; answered && next < line.size(); next++) {
            Kept kept = line.get(next);
            WorkSource.Fetch read = answer(deadline, () -> tracker.fetch(kept.issue()));
            if (Thread.currentThread().isInterrupted()) return;
            answered = read instanceof WorkSource.Fetch.Found || read != null && read.accessLost();
            if (read instanceof WorkSource.Fetch.Found found) keep(source, kept.id(), found.ticket().observedTitle());
            else if (!answered) moveToTheEnd(kept.id());
        }
        // The reason stays out of the log, because it may quote the tracker.
        if (!answered) LOG.infof("The check of ticket titles of work source %s stopped early: the tracker gave no usable answer", source.id());
    }

    /** What the tracker answers before the deadline, or null. */
    private static <T> T answer(long deadline, Callable<T> read) {
        FutureTask<T> task = new FutureTask<>(read);
        Thread.ofVirtual().start(task);
        try {
            return task.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | TimeoutException unanswered) {
            return null;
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
