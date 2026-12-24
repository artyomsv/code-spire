package dev.codespire.worksource;

import java.time.Instant;
import java.util.Set;

/**
 * Transient tracker content. Never persist this record in a workflow projection, event or inbox. The title alone is kept,
 * encrypted, on the work item (ADR-043); the body and the comments are not.
 *
 * @param changedAt the tracker's time of the ticket's last change, or null when it gave none
 */
public record WorkTicket(WorkIssueLocation location, String title, String body,
                         String trackerStatus, Set<String> currentLabels, Instant changedAt) {
    public WorkTicket { currentLabels = Set.copyOf(currentLabels); }

    public WorkTicket(WorkIssueLocation location, String title, String body, String trackerStatus, Set<String> currentLabels) {
        this(location, title, body, trackerStatus, currentLabels, null);
    }

    public TicketTitle observedTitle() { return new TicketTitle(title, changedAt); }
}
