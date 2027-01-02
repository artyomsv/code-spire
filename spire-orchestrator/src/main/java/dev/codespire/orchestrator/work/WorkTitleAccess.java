package dev.codespire.orchestrator.work;

import dev.codespire.http.AccessLost;
import dev.codespire.worksource.*;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Notes what the tracker lets the account read, so that stored ticket titles are hidden while it does not
 * (artyomsv/code-spire#643, ADR-043). A refused read counts against what it covers, the source or the ticket; a good read
 * counts for each ticket that it names. A rate limit, a timeout and a server fault say nothing about access and change nothing.
 *
 * <p>A refused ticket does not say whether the others are refused too, for example because GitHub Issues are switched off, and
 * a scan with a pending batch does not read the list. So a refused ticket makes the same client ask the list, once.
 *
 * <p>Every read notes when it began, before it asks the tracker, and {@link TitleReadOrder} says what the times mean. Each of
 * them is moved by one statement that waits for its row, so no other writer can make it miss. The same time goes with the title
 * that the read gives to {@link WorkItemTitles}.
 */
@ApplicationScoped
class WorkTitleAccess {
    private static final Logger LOG = Logger.getLogger(WorkTitleAccess.class);
    /** Only an answer to the present source and account counts: a late one, to an earlier token, is dropped. */
    private static final String PRESENT = " AND s.id = ? AND s.revision = ? AND a.id = ? AND a.revision = ?";
    private static final String REFUSE_SOURCE = "UPDATE work_source s SET titles_refused_at = " + TitleReadOrder.forward("s.titles_refused_at")
            + " FROM scm_provider a WHERE a.id = s.account_id" + PRESENT;
    private static final String TICKETS = " FROM work_source s JOIN scm_provider a ON a.id = s.account_id WHERE s.id = w.source_id" + PRESENT
            + " AND (w.issue_id = ANY(?) OR w.issue_key = ?)";
    /** An answered ticket goes to the end of the line of {@link WorkTitleRecheck}, whatever the answer. */
    private static final String REFUSE_TICKET = "UPDATE work_item w SET title_checked_at = now(), title_refused_at = "
            + TitleReadOrder.forward("w.title_refused_at") + TICKETS;
    private static final String SEE_TICKETS = "UPDATE work_item w SET title_checked_at = now(), title_seen_at = "
            + TitleReadOrder.forward("w.title_seen_at") + TICKETS;

    @Inject
    DataSource dataSource;

    /** The tickets a read names, by their stable ids, or one by its key before that id is known. */
    private record Tickets(List<String> ids, String key) {
        static Tickets of(WorkIssueLocation issue) {
            return of(List.of(issue));
        }

        static Tickets of(List<WorkIssueLocation> issues) {
            return new Tickets(issues.stream().map(issue -> issue.ref().issueId()).toList(), null);
        }
    }

    // Only the observation opening this client needs advance notice of a refusal.
    private static final ScopedValue<Probe> OPENING = ScopedValue.newInstance();

    static WorkSource open(Supplier<WorkSource> factory, Probe probe) {
        return ScopedValue.where(OPENING, probe).call(factory::get);
    }

    /** The client that {@code opening} makes; it reads the repository or project itself, so it can be refused already. */
    WorkSource watched(WorkSourceRegistry.Source source, Supplier<WorkSource> opening) {
        return new Watched(source, ofSource(new Read(source, now()), opening, OPENING.orElse(Probe.UNCOUNTED)));
    }

    /** Whether this client asked the list after a refused ticket: one request more, which a counted read adds to its own. */
    static boolean hasAskedTheList(WorkSource client) {
        return client instanceof Watched watched && watched.listAsked.get();
    }

    enum Check { NONE, SUPPRESSED, LISTED, REFUSED, LIMITED, INCONCLUSIVE, OPEN_REFUSED }

    /** Only the check triggered by this fetch counts. A previous list on this client proves nothing. */
    record Access(WorkSource.Fetch.Refusal ticket, Check check, Instant probeRetryAt) {
        static final Access NONE = new Access(WorkSource.Fetch.Refusal.NONE, Check.NONE, null);
        static final Access OPEN_REFUSED = new Access(WorkSource.Fetch.Refusal.NONE, Check.OPEN_REFUSED, null);

        boolean sourceRefused() { return check == Check.REFUSED || check == Check.OPEN_REFUSED; }
    }

    record Fetched(WorkSource.Fetch answer, Access access) {}

    /** The observer can stop waiting between a ticket refusal and the answer to its list request. */
    interface Probe {
        Probe UNCOUNTED = new Probe() {};
        default void refused(WorkSource.Fetch.Refusal ticket) {}
        default void sending() {}
        default void openingRefused() {}
    }

    static Fetched fetch(WorkSource client, WorkIssueLocation issue, Probe probe) {
        if (client instanceof Watched watched) return watched.fetchWithAccess(issue, probe);
        WorkSource.Fetch answer = client.fetch(issue);
        return new Fetched(answer, answer instanceof WorkSource.Fetch.Unavailable unavailable
                ? new Access(unavailable.refusal(), Check.NONE, null) : Access.NONE);
    }

    /** One read of the tracker, and when it began by the database's clock; null when that could not be asked. */
    private record Read(WorkSourceRegistry.Source source, Timestamp started) {
        Instant start() {
            return started == null ? null : started.toInstant();
        }
    }

    private <T> T ofSource(Read read, Supplier<T> asking) {
        return ofSource(read, asking, Probe.UNCOUNTED);
    }

    private <T> T ofSource(Read read, Supplier<T> asking, Probe opening) {
        try {
            return asking.get();
        } catch (RuntimeException failure) {
            if (accessLost(failure)) {
                opening.openingRefused();
                mark(refused(read), REFUSE_SOURCE, null);
            }
            throw failure;
        }
    }

    static boolean accessLost(RuntimeException failure) {
        return failure instanceof WorkSourceException safe ? safe.accessLost() : AccessLost.causedBy(failure);
    }

    private Timestamp now() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT clock_timestamp()");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getTimestamp(1);
        } catch (SQLException failure) {
            LOG.warnf(failure, "The start of a tracker read was not noted, so its ticket titles are not kept");
            return null;
        }
    }

    /** A refusal whose start is not known still hides: it counts as begun now. */
    private Read refused(Read read) {
        return read.started() == null ? new Read(read.source(), now()) : read;
    }

    /**
     * Never fails the read it is called beside. The next read decides again.
     *
     * @param tickets for a statement over {@link #TICKETS}, else null
     */
    private void mark(Read read, String sql, Tickets tickets) {
        if (read.started() == null) return;
        WorkSourceRegistry.Source source = read.source();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, read.started());
            ps.setObject(2, source.id());
            ps.setObject(3, source.version().source());
            ps.setObject(4, source.accountId());
            ps.setObject(5, source.version().account());
            if (tickets != null) {
                ps.setArray(6, c.createArrayOf("text", tickets.ids().toArray()));
                ps.setString(7, tickets.key());
            }
            ps.executeUpdate();
        } catch (SQLException failure) {
            LOG.warnf(failure, "Access to ticket titles was not recorded for work source %s", source.id());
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

        @Override public WorkPage<WorkIssueLocation> candidates(String cursor) {
            Read read = begin();
            WorkPage<WorkIssueLocation> page = ofSource(read, () -> tracker.candidates(cursor));
            named(read, page.items());
            return page;
        }
        @Override public WorkPage<ListedIssue> probeIssues() { return ofSource(begin(), tracker::probeIssues); }
        @Override public WorkPage<ListedIssue> listedIssues(String cursor) { return listing(() -> tracker.listedIssues(cursor)); }
        @Override public WorkPage<ListedIssue> listedIssues(String cursor, Instant since) {
            return listing(() -> tracker.listedIssues(cursor, since));
        }

        private WorkPage<ListedIssue> listing(Supplier<WorkPage<ListedIssue>> asking) {
            Read read = begin();
            WorkPage<ListedIssue> page = ofSource(read, asking);
            named(read, page.items().stream().map(ListedIssue::issue).toList());
            return new WorkPage<>(page.items().stream().map(listed -> listed.title() == null ? listed
                    : listed.titled(listed.title().startedAt(read.start()))).toList(), page.nextCursor());
        }

        /** A list says that the account may read what it names, and nothing about what it leaves out. A list of changes leaves out most. */
        private void named(Read read, List<WorkIssueLocation> issues) {
            if (!issues.isEmpty()) mark(read, SEE_TICKETS, Tickets.of(issues));
        }

        @Override public Fetch fetch(WorkIssueLocation issue) {
            return fetchWithAccess(issue, Probe.UNCOUNTED).answer();
        }

        private Fetched fetchWithAccess(WorkIssueLocation issue, Probe probe) {
            Read read = begin();
            Fetch answer = tracker.fetch(issue);
            if (answer instanceof Fetch.Unavailable unavailable && unavailable.accessLost()) {
                probe.refused(unavailable.refusal());
                mark(refused(read), REFUSE_TICKET, Tickets.of(issue));
                return new Fetched(answer, askTheList(unavailable.refusal(), probe));
            }
            if (!(answer instanceof Fetch.Found found)) return new Fetched(answer, Access.NONE);
            mark(read, SEE_TICKETS, Tickets.of(issue));
            return new Fetched(new Fetch.Found(found.ticket().startedAt(read.start())), Access.NONE);
        }

        /** Before the tracker is asked. */
        private Read begin() {
            return new Read(source, now());
        }

        /** Only whether the source is refused too: a row in the answer does not undo the refusal of the ticket itself. */
        private Access askTheList(Fetch.Refusal ticket, Probe probe) {
            if (!listAsked.compareAndSet(false, true)) return new Access(ticket, Check.SUPPRESSED, null);
            Read read = begin();
            probe.sending();
            try {
                var page = tracker.probeIssues();
                return new Access(ticket, page == null ? Check.INCONCLUSIVE : Check.LISTED, null);
            } catch (RuntimeException failure) {
                LOG.debugf("The ticket list of work source %s gave no answer after a refused ticket", source.id());
                Instant retryAt = WorkSourceException.retryAtOf(failure);
                if (retryAt != null) return new Access(ticket, Check.LIMITED, retryAt);
                if (!accessLost(failure)) return new Access(ticket, Check.INCONCLUSIVE, null);
                mark(refused(read), REFUSE_SOURCE, null);
                return new Access(ticket, Check.REFUSED, null);
            }
        }

        /** Marks nothing: {@link WorkEvidence} always reads the ticket itself next, and that answer decides. */
        @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor) { return tracker.labelEvents(issue, cursor); }

        @Override public WorkIssueLocation resolve(String issueKey) {
            return ofTicket(new Tickets(List.of(), issueKey), () -> tracker.resolve(issueKey));
        }
        @Override public WorkPage<WorkSourceActivity> activities(WorkIssueLocation issue, String cursor) {
            return ofTicket(Tickets.of(issue), () -> tracker.activities(issue, cursor));
        }
        @Override public String comment(WorkIssueLocation issue, String text, String effectId) {
            return ofTicket(Tickets.of(issue), () -> tracker.comment(issue, text, effectId));
        }
        @Override public String reply(WorkIssueLocation issue, Reply reply) {
            return ofTicket(Tickets.of(issue), () -> tracker.reply(issue, reply));
        }
        @Override public String findComment(WorkIssueLocation issue, String text, String effectId) {
            return ofTicket(Tickets.of(issue), () -> tracker.findComment(issue, text, effectId));
        }
        @Override public void transition(WorkIssueLocation issue, String transitionId, String effectId) {
            ofTicket(Tickets.of(issue), () -> {
                tracker.transition(issue, transitionId, effectId);
                return null;
            });
        }
        @Override public boolean transitionApplied(WorkIssueLocation issue, String transitionId, String effectId) {
            return ofTicket(Tickets.of(issue), () -> tracker.transitionApplied(issue, transitionId, effectId));
        }

        private <T> T ofTicket(Tickets ticket, Supplier<T> asking) {
            Read read = begin();
            try {
                return asking.get();
            } catch (RuntimeException failure) {
                if (accessLost(failure)) mark(refused(read), REFUSE_TICKET, ticket);
                throw failure;
            }
        }
    }
}
