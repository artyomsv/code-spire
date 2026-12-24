package dev.codespire.worksource;

import java.util.Set;

/**
 * Transient tracker content. Never persist this record in a workflow projection, event or inbox. The title alone is kept,
 * encrypted, on the work item (ADR-043); the body and the comments are not.
 */
public record WorkTicket(WorkIssueLocation location, String title, String body,
                         String trackerStatus, Set<String> currentLabels) {
    public WorkTicket { currentLabels = Set.copyOf(currentLabels); }
}
