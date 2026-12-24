package dev.codespire.orchestrator.work;

import dev.codespire.http.AccessLost;
import dev.codespire.worksource.*;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Hides stored ticket titles that the tracker no longer lets the account read (artyomsv/code-spire#643, ADR-043). A refused
 * read hides the titles it covers, the source's or the ticket's, and a later successful read of the same thing shows them
 * again. A rate limit, a timeout and a server fault say nothing about access and change nothing.
 *
 * <p>A refused ticket does not say whether the others are refused too, for example because GitHub Issues are switched off, and
 * a scan with a pending batch does not read the list. So a refused ticket makes the same client ask the list, once.
 */
@ApplicationScoped
class WorkTitleAccess {
    private static final Logger LOG = Logger.getLogger(WorkTitleAccess.class);
    /** Only an answer to the present source and account counts: a late one, to an earlier token, is dropped. */
    private static final String MARK_SOURCE = """
            UPDATE work_source s SET titles_refused = ? FROM scm_provider a
            WHERE a.id = s.account_id AND s.titles_refused <> ? AND s.id = ? AND s.revision = ? AND a.id = ? AND a.revision = ?""";
    private static final String MARK_TICKET = """
            UPDATE work_item w SET title_refused = ? FROM work_source s JOIN scm_provider a ON a.id = s.account_id
            WHERE s.id = w.source_id AND w.title_refused <> ? AND s.id = ? AND s.revision = ? AND a.id = ? AND a.revision = ?
            AND (w.issue_id = ? OR w.issue_key = ?)""";

    @Inject
    DataSource dataSource;

    /** The ticket a read names, by its stable id, or by its key before that id is known. The other one is null. */
    private record Ticket(String id, String key) {
        static Ticket of(WorkIssueLocation issue) {
            return new Ticket(issue.ref().issueId(), null);
        }
    }

    /** The client that {@code opening} makes; it reads the repository or project itself, so it can be refused already. */
    WorkSource watched(WorkSourceRegistry.Source source, Supplier<WorkSource> opening) {
        return new Watched(source, ofSource(source, opening));
    }

    /** Whether this client asked the list after a refused ticket: one request more, which a counted read adds to its own. */
    static boolean hasAskedTheList(WorkSource client) {
        return client instanceof Watched watched && watched.listAsked.get();
    }

    private <T> T ofSource(WorkSourceRegistry.Source source, Supplier<T> read) {
        try {
            return read.get();
        } catch (RuntimeException failure) {
            if (accessLost(failure)) markSource(source, true);
            throw failure;
        }
    }

    private static boolean accessLost(RuntimeException failure) {
        return failure instanceof WorkSourceException safe ? safe.accessLost() : AccessLost.causedBy(failure);
    }

    private void markSource(WorkSourceRegistry.Source source, boolean refused) {
        mark(MARK_SOURCE, refused, refused, source.id(), source.version().source(), source.accountId(), source.version().account());
    }

    private void markTicket(WorkSourceRegistry.Source source, Ticket ticket, boolean refused) {
        mark(MARK_TICKET, refused, refused, source.id(), source.version().source(), source.accountId(), source.version().account(),
                ticket.id(), ticket.key());
    }

    /** Never fails the read it is called beside. The next read decides again. */
    private void mark(String sql, Object... values) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) ps.setObject(index + 1, values[index]);
            ps.executeUpdate();
        } catch (SQLException failure) {
            LOG.warnf(failure, "Access to ticket titles was not recorded for work source %s", values[2]);
        }
    }

    /** Every method is delegated, the ones with a default too: a default would hide what the adapter does. */
    final class Watched implements WorkSource {
        private final WorkSourceRegistry.Source source;
        private final WorkSource tracker;
        private final AtomicBoolean listAsked = new AtomicBoolean();

        private Watched(WorkSourceRegistry.Source source, WorkSource tracker) {
            this.source = source;
            this.tracker = tracker;
        }

        @Override public Set<Capability> capabilities() { return tracker.capabilities(); }
        @Override public String capabilityDetail() { return tracker.capabilityDetail(); }
        @Override public boolean pollsActivities() { return tracker.pollsActivities(); }

        @Override public WorkPage<WorkIssueLocation> candidates(String cursor) { return listing(() -> tracker.candidates(cursor)); }
        @Override public WorkPage<ListedIssue> listedIssues(String cursor) { return listing(() -> tracker.listedIssues(cursor)); }
        /** A list of changes that names no ticket is still an answer: the account may read the source. */
        @Override public WorkPage<ListedIssue> listedIssues(String cursor, Instant since) {
            return listing(() -> tracker.listedIssues(cursor, since));
        }

        @Override public Fetch fetch(WorkIssueLocation issue) {
            Fetch read = tracker.fetch(issue);
            if (read.accessLost()) {
                markTicket(source, Ticket.of(issue), true);
                askTheList();
            } else if (read instanceof Fetch.Found) markTicket(source, Ticket.of(issue), false);
            return read;
        }

        private void askTheList() {
            if (!listAsked.compareAndSet(false, true)) return;
            try {
                listedIssues(null);
            } catch (RuntimeException failure) {
                // A refusal is recorded by now, and any other failure says nothing. The caller asked for the ticket only.
                LOG.debugf("The ticket list of work source %s gave no answer after a refused ticket", source.id());
            }
        }

        /** Marks nothing: {@link WorkEvidence} always reads the ticket itself next, and that answer decides. */
        @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor) { return tracker.labelEvents(issue, cursor); }

        @Override public WorkIssueLocation resolve(String issueKey) {
            return ofTicket(new Ticket(null, issueKey), () -> tracker.resolve(issueKey));
        }
        @Override public WorkPage<WorkSourceActivity> activities(WorkIssueLocation issue, String cursor) {
            return ofTicket(Ticket.of(issue), () -> tracker.activities(issue, cursor));
        }
        @Override public String comment(WorkIssueLocation issue, String text, String effectId) {
            return ofTicket(Ticket.of(issue), () -> tracker.comment(issue, text, effectId));
        }
        @Override public String reply(WorkIssueLocation issue, Reply reply) {
            return ofTicket(Ticket.of(issue), () -> tracker.reply(issue, reply));
        }
        @Override public String findComment(WorkIssueLocation issue, String text, String effectId) {
            return ofTicket(Ticket.of(issue), () -> tracker.findComment(issue, text, effectId));
        }
        @Override public void transition(WorkIssueLocation issue, String transitionId, String effectId) {
            ofTicket(Ticket.of(issue), () -> {
                tracker.transition(issue, transitionId, effectId);
                return null;
            });
        }
        @Override public boolean transitionApplied(WorkIssueLocation issue, String transitionId, String effectId) {
            return ofTicket(Ticket.of(issue), () -> tracker.transitionApplied(issue, transitionId, effectId));
        }

        private <T> T listing(Supplier<T> read) {
            T page = ofSource(source, read);
            markSource(source, false);
            return page;
        }

        private <T> T ofTicket(Ticket ticket, Supplier<T> read) {
            try {
                return read.get();
            } catch (RuntimeException failure) {
                if (accessLost(failure)) markTicket(source, ticket, true);
                throw failure;
            }
        }
    }
}
