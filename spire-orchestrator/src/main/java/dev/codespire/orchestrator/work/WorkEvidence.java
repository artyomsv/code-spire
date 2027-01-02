package dev.codespire.orchestrator.work;

import dev.codespire.worksource.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/**
 * Complete audit and two matching current-label reads, bounded as one remote observation.
 *
 * @param state confirmed only when both ticket reads match apart from their read times
 * @param title the ticket's title at the second read, or null when the observation failed; ticket text, so never log it
 */
public record WorkEvidence(WorkIssueLocation issue, List<CurrentLabel> labels, String failure, TicketTitle title,
                           Reading reading, String ticketDigest, WorkTicket.State state) implements WorkObservation {
    /** Failures that a later read may not repeat: an outage, a rate limit, or labels that moved while they were read. */
    static final Set<String> TRANSIENT = Set.of("tracker_unavailable", "tracker_changed_during_read", WorkRateWait.REASON);
    /** The ticket's history is longer than one observation reads. Reading it again gives the same answer. */
    static final String AUDIT_TOO_LONG = "label_audit_too_long";
    /** Bind ticket facts only. Each observation has its own read time and request count. */
    record ResumeFacts(WorkIssueLocation issue, List<CurrentLabel> labels, String failure, String ticketDigest, WorkTicket.State state) {}

    ResumeFacts resumeFacts() {
        return new ResumeFacts(issue, labels, failure, ticketDigest, state);
    }

    private static final int MAX_AUDIT_PAGES = 20;
    private static final int MAX_AUDIT_EVENTS = 2000;

    /** How far the audit got that says who applied each label. */
    enum Audit {
        ANSWERED,
        /** This source has none. */
        NONE,
        /** It did not answer although this source has one, so a later read can attribute labels that this one could not. */
        FAILED,
        /** It answered, and it goes on after the last page that one observation reads. */
        TOO_LONG
    }

    record Failure(Instant retryAt, WorkTitleAccess.Access access) {}

    /** Counts requests even when the caller stops waiting for an answer. */
    record Reading(Failure failure, Audit audit, int requests) {
        static final Reading NONE = new Reading(new Failure(null, WorkTitleAccess.Access.NONE), Audit.ANSWERED, 0);

        Instant retryAt() { return failure.retryAt(); }
        WorkTitleAccess.Access access() { return failure.access(); }
        boolean auditFailed() { return audit == Audit.FAILED; }
    }

    public WorkEvidence { labels = List.copyOf(labels); }

    public WorkEvidence(WorkIssueLocation issue, List<CurrentLabel> labels, String failure) {
        this(issue, labels, failure, null, Reading.NONE, null, WorkTicket.State.UNKNOWN);
    }

    /** When a tracker that refused this observation for its rate limit answers again; null for any other result. */
    Instant retryAt() { return reading.retryAt(); }

    /**
     * The same observation for a caller that decides from it and is not followed by another read of the ticket. A label
     * audit that did not answer, or not to its end, is then no answer at all: taken as labels nobody applied, it would
     * stop a labelled ticket that no list of changes names again, and give a change of policy as the reason.
     */
    WorkEvidence orUnanswered() {
        return failure == null && reading.audit() == Audit.TOO_LONG ? failed(issue, AUDIT_TOO_LONG, reading) : orReadAgain();
    }

    /**
     * The same observation for a caller that records what the ticket shows. Only an audit that a later read may answer is
     * no answer; one that is too long is recorded, and its item says that nobody could name who applied the label.
     */
    WorkEvidence orReadAgain() {
        return failure == null && reading.auditFailed() ? failed(issue, "tracker_unavailable", reading) : this;
    }

    private static WorkEvidence failed(WorkIssueLocation issue, String failure, Reading reading) {
        return new WorkEvidence(issue, List.of(), failure, null, reading, null, WorkTicket.State.UNKNOWN);
    }

    private static Instant retryAt(WorkSource.Fetch fetch) {
        return fetch instanceof WorkSource.Fetch.Unavailable unavailable ? unavailable.retryAt() : null;
    }

    /** What the work item keeps of the ticket: its title and the names of all its labels, or null when it was not read. */
    TicketTitle observed() {
        return title == null ? null : title.labelled(labels.stream().map(CurrentLabel::label).collect(java.util.stream.Collectors.toSet()));
    }

    public static WorkEvidence collect(Supplier<WorkSource> factory, WorkIssueLocation issue, LabelEvent hint) {
        return (WorkEvidence) collect(factory, new Query(issue, hint, Mode.AUDIT));
    }

    static WorkObservation intake(Supplier<WorkSource> factory, WorkIssueLocation issue, LabelEvent hint) {
        return collect(factory, new Query(issue, hint, Mode.INTAKE));
    }

    static WorkObservation closureOnly(Supplier<WorkSource> factory, WorkIssueLocation issue) {
        return collect(factory, new Query(issue, null, Mode.CLOSURE));
    }

    private enum Mode { AUDIT, INTAKE, CLOSURE }

    private record Query(WorkIssueLocation issue, LabelEvent hint, Mode mode) {}

    private static WorkObservation collect(Supplier<WorkSource> factory, Query query) {
        Request request = new Request(query.issue(), query.hint(), query.mode());
        FutureTask<WorkObservation> task = new FutureTask<>(() -> observe(factory, request));
        Thread.ofVirtual().start(task);
        try { return task.get(20, TimeUnit.SECONDS); }
        catch (Exception failure) {
            WorkEvidence result = request.stop(WorkSourceException.retryAtOf(failure.getCause()));
            task.cancel(true);
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            return result;
        }
    }

    private static WorkObservation observe(Supplier<WorkSource> factory, Request request) {
        WorkSource source;
        try { source = WorkTitleAccess.open(factory, request); }
        catch (RuntimeException failure) {
            if (!WorkTitleAccess.accessLost(failure)) throw failure;
            return request.unavailable(WorkSourceException.retryAtOf(failure), WorkTitleAccess.Access.OPEN_REFUSED);
        }
        return read(source, request);
    }

    static WorkEvidence read(WorkSource source, WorkIssueLocation requested, LabelEvent hint) {
        return (WorkEvidence) read(source, new Request(requested, hint, Mode.AUDIT));
    }

    /** What is asked, and how many requests that sent so far. A read that is cut off still knows what it cost. */
    private static final class Request implements WorkTitleAccess.Probe {
        private final WorkIssueLocation issue;
        private final LabelEvent hint;
        private final Mode mode;
        private int sent;
        private boolean stopped;
        private WorkTitleAccess.Access access = WorkTitleAccess.Access.NONE;

        Request(WorkIssueLocation issue, LabelEvent hint, Mode mode) {
            this.mode = mode;
            this.issue = issue;
            this.hint = hint;
        }

        @Override public synchronized void refused(WorkSource.Fetch.Refusal ticket) {
            access = new WorkTitleAccess.Access(ticket, WorkTitleAccess.Check.INCONCLUSIVE, null);
        }

        @Override public synchronized void openingRefused() { access = WorkTitleAccess.Access.OPEN_REFUSED; }

        /** Count dispatch and freeze the timeout result under the same lock. Never hold it across I/O. */
        @Override public synchronized void sending() {
            if (stopped) throw new CancellationException();
            sent++;
        }

        synchronized WorkEvidence stop(Instant retryAt) {
            stopped = true;
            return unavailable(retryAt, access);
        }

        WorkTitleAccess.Fetched fetch(WorkSource source, WorkIssueLocation location) {
            sending();
            return WorkTitleAccess.fetch(source, location, this);
        }

        WorkPage<LabelEvent> labelEvents(WorkSource source, WorkIssueLocation location, String cursor) {
            sending();
            return source.labelEvents(location, cursor);
        }

        Reading reading(Instant retryAt, Audit audit) { return new Reading(new Failure(retryAt, WorkTitleAccess.Access.NONE), audit, sent); }

        /** An observation that did not answer: named for the rate limit when the tracker said when to come back. */
        WorkEvidence unavailable(Instant retryAt) {
            return unavailable(retryAt, WorkTitleAccess.Access.NONE);
        }

        WorkEvidence unavailable(Instant retryAt, WorkTitleAccess.Access access) {
            return failed(issue, retryAt == null ? "tracker_unavailable" : WorkRateWait.REASON,
                    new Reading(new Failure(retryAt, access), Audit.ANSWERED, sent));
        }
    }

    /** @param retryAt when a rate limit refused the audit; its events then count for nothing */
    private record Audited(List<LabelEvent> events, Audit end, Instant retryAt) {}

    private static WorkObservation read(WorkSource source, Request request) {
        var first = request.fetch(source, request.issue);
        if (!(first.answer() instanceof WorkSource.Fetch.Found before))
            return request.unavailable(retryAt(first.answer()), first.access());
        WorkIssueLocation location = before.ticket().location();
        if (!request.issue.ref().equals(location.ref()))
            return failed(request.issue, "issue_identity_changed", request.reading(null, Audit.ANSWERED));
        if (request.mode != Mode.AUDIT) {
            if (before.ticket().state() == WorkTicket.State.CLOSED)
                return new WorkObservation.Closed(before, request.reading(null, Audit.NONE));
            if (before.ticket().state() != WorkTicket.State.OPEN) return request.unavailable(null);
            if (request.mode == Mode.CLOSURE) return new WorkObservation.Current(before, request.reading(null, Audit.NONE));
        }
        return confirm(source, request, before);
    }

    private static WorkObservation confirm(WorkSource source, Request request, WorkSource.Fetch.Found before) {
        WorkIssueLocation location = before.ticket().location();
        Audited audited = audit(source, request, location);
        // A limit is not an audit that cannot be had: labels must not lose their applier for it.
        if (audited.retryAt() != null) return request.unavailable(audited.retryAt());
        var second = request.fetch(source, location);
        if (!(second.answer() instanceof WorkSource.Fetch.Found after))
            return request.unavailable(retryAt(second.answer()), second.access());
        Reading reading = request.reading(null, audited.end());
        if (!location.ref().equals(after.ticket().location().ref())
                || !before.ticket().currentLabels().equals(after.ticket().currentLabels()))
            return failed(request.issue, "tracker_changed_during_read", reading);
        boolean complete = audited.end() == Audit.ANSWERED;
        // A verified hint can explain an unknown label, but cannot complete a missing audit page.
        if (!complete && request.hint != null) audited.events().addFirst(request.hint);
        boolean consistent = before.ticket().startedAt(null).equals(after.ticket().startedAt(null));
        if (request.mode != Mode.AUDIT && !consistent) return failed(request.issue, "tracker_changed_during_read", reading);
        return new WorkEvidence(after.ticket().location(), LabelReconciler.reconcile(
                request.issue.ref(), after.ticket().currentLabels(), audited.events(), complete), null, after.ticket().observedTitle(), reading,
                consistent ? digest(after.ticket()) : null, consistent ? after.ticket().state() : WorkTicket.State.UNKNOWN);
    }

    private static Audited audit(WorkSource source, Request request, WorkIssueLocation location) {
        List<LabelEvent> events = new ArrayList<>();
        Set<String> cursors = new HashSet<>();
        String cursor = null;
        try {
            for (int page = 0; page < MAX_AUDIT_PAGES; page++) {
                WorkPage<LabelEvent> result = request.labelEvents(source, location, cursor);
                events.addAll(result.items());
                if (events.size() > MAX_AUDIT_EVENTS) return new Audited(events, Audit.TOO_LONG, null);
                cursor = result.nextCursor();
                if (cursor == null) return new Audited(events, Audit.ANSWERED, null);
                // A page that names itself as the next one is a wrong answer, and not a long history.
                if (!cursors.add(cursor)) return new Audited(events, Audit.FAILED, null);
            }
            return new Audited(events, Audit.TOO_LONG, null);
        } catch (RuntimeException unavailable) {
            boolean hasAudit = source.capabilities().contains(WorkSource.Capability.LABEL_AUDIT);
            return new Audited(events, hasAudit ? Audit.FAILED : Audit.NONE, WorkSourceException.retryAtOf(unavailable));
        }
    }

    /** A changed body invalidates a resume preview without changing ordinary label reconciliation. */
    static String digest(WorkTicket ticket) {
        StringBuilder text = new StringBuilder();
        for (String value : Arrays.asList(ticket.title(), ticket.body(), ticket.trackerStatus())) {
            text.append(value == null ? -1 : value.length()).append(':').append(value);
        }
        return dev.codespire.contract.work.WorkPreparation.digest(text.toString());
    }
}
