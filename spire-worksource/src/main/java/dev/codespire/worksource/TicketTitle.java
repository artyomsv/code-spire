package dev.codespire.worksource;

import java.time.Instant;
import java.util.Set;

/**
 * A ticket's title, and the names of its labels, as one read of the tracker gave them. Ticket text, so never log it.
 *
 * @param changedAt the tracker's own time of the ticket's last change, which orders two reads that finish out of order;
 *                  null when the tracker gave none
 * @param labels the names of all labels of the ticket, or null when the read did not give a complete list
 * @param readStartedAt when the caller began the read, by the caller's clock; null from an adapter, which does not know it
 */
public record TicketTitle(String text, Instant changedAt, Set<String> labels, Instant readStartedAt) {
    public TicketTitle { labels = labels == null ? null : Set.copyOf(labels); }

    public TicketTitle(String text, Instant changedAt, Set<String> labels) {
        this(text, changedAt, labels, null);
    }

    public TicketTitle(String text, Instant changedAt) {
        this(text, changedAt, null);
    }

    public TicketTitle labelled(Set<String> labels) {
        return new TicketTitle(text, changedAt, labels, readStartedAt);
    }

    public TicketTitle startedAt(Instant start) {
        return new TicketTitle(text, changedAt, labels, start);
    }
}
