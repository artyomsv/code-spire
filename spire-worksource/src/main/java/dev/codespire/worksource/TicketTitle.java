package dev.codespire.worksource;

import java.time.Instant;

/**
 * A ticket's title as one read of the tracker gave it. Ticket text, so never log it.
 *
 * @param changedAt the tracker's own time of the ticket's last change, which orders two reads that finish out of order;
 *                  null when the tracker gave none
 */
public record TicketTitle(String text, Instant changedAt) {}
