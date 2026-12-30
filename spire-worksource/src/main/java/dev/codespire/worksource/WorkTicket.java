package dev.codespire.worksource;

import java.time.Instant;
import java.util.Set;

/**
 * Transient tracker content. Never persist this record in a workflow projection, event or inbox. The title alone is kept,
 * encrypted, on the work item (ADR-043); the body and the comments are not.
 *
 * @param state confirmed by the ticket read, independent of the display value in trackerStatus
 * @param changedAt the tracker's time of the ticket's last change, or null when it gave none
 * @param readStartedAt as in {@link TicketTitle}
 */
public record WorkTicket(WorkIssueLocation location, String title, String body,
                         String trackerStatus, Set<String> currentLabels, Instant changedAt, Instant readStartedAt,
                         State state) {
    public enum State { OPEN, CLOSED, UNKNOWN }

    public WorkTicket {
        currentLabels = Set.copyOf(currentLabels);
        if (state == null) state = State.UNKNOWN;
    }

    public WorkTicket(WorkIssueLocation location, String title, String body, String trackerStatus, Set<String> currentLabels,
                      Instant changedAt, Instant readStartedAt) {
        this(location, title, body, trackerStatus, currentLabels, changedAt, readStartedAt, State.UNKNOWN);
    }

    public WorkTicket(WorkIssueLocation location, String title, String body, String trackerStatus, Set<String> currentLabels,
                      Instant changedAt) {
        this(location, title, body, trackerStatus, currentLabels, changedAt, null);
    }

    public WorkTicket(WorkIssueLocation location, String title, String body, String trackerStatus, Set<String> currentLabels) {
        this(location, title, body, trackerStatus, currentLabels, null);
    }

    public WorkTicket startedAt(Instant start) {
        return new WorkTicket(location, title, body, trackerStatus, currentLabels, changedAt, start, state);
    }

    public TicketTitle observedTitle() { return new TicketTitle(title, changedAt).startedAt(readStartedAt); }
}
