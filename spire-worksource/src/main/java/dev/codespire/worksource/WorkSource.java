package dev.codespire.worksource;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/** A source instance is bound to one registered scope and explicit account by composition. */
public interface WorkSource {
    enum Capability { CANDIDATES, LABEL_AUDIT, COMMENT, TRANSITION }

    Set<Capability> capabilities();
    default String capabilityDetail() { return "Consult the selected source's supported operations."; }
    WorkPage<WorkIssueLocation> candidates(String cursor);

    /**
     * Only a complete list can rule labels out. Names never establish who applied a label.
     *
     * @param title the ticket's title, or null when the listing did not give it
     */
    record ListedIssue(WorkIssueLocation issue, Set<String> labels, TicketTitle title) {
        public ListedIssue { labels = labels == null ? null : Set.copyOf(labels); }

        public static ListedIssue known(WorkIssueLocation issue, Set<String> labels) {
            return new ListedIssue(issue, java.util.Objects.requireNonNull(labels), null);
        }

        public static ListedIssue unknown(WorkIssueLocation issue) {
            return new ListedIssue(issue, null, null);
        }

        public ListedIssue titled(TicketTitle title) {
            return new ListedIssue(issue, labels, title);
        }

        public Optional<Set<String>> completeLabels() { return Optional.ofNullable(labels); }
    }

    default WorkPage<ListedIssue> listedIssues(String cursor) {
        var page = candidates(cursor);
        return new WorkPage<>(page.items().stream().map(ListedIssue::unknown).toList(),
                page.nextCursor());
    }

    /**
     * The same list without the tickets that did not change after {@code since}. A source may return more than that,
     * never less, and one that cannot filter returns everything. A cursor belongs to the {@code since} it came from.
     *
     * @param since null for the full list
     */
    default WorkPage<ListedIssue> listedIssues(String cursor, Instant since) {
        return listedIssues(cursor);
    }

    Fetch fetch(WorkIssueLocation issue);
    /** Resolve an operator-entered key inside this source, then use the stable identity for later reads. */
    default WorkIssueLocation resolve(String issueKey) {
        throw new WorkSourceException("Ticket reference resolution is unavailable for this source");
    }
    WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor);

    /** Authenticated polling alternative to signed comment deliveries. No prose crosses this boundary. */
    default WorkPage<WorkSourceActivity> activities(WorkIssueLocation issue,String cursor) {
        throw new WorkSourceException("Tracker answer polling is unavailable for this source");
    }
    default boolean pollsActivities() {return false;}

    /**
     * Writes use a distinct facade from the context provider's read-only interface. The reads before a write run in
     * {@link WorkSourceException#beforeWrite}, so a tracker outage or a timeout there does not look like an uncertain write.
     */
    String comment(WorkIssueLocation issue, String text, String effectId);
    void transition(WorkIssueLocation issue, String transitionId, String effectId);

    /** What to write about {@code commentId}, a comment that people wrote on the ticket or on its pull request. */
    record Reply(String commentId, String text, String effectId) {}

    /**
     * Writes a comment as {@link #comment} does, but only when everyone who can read the ticket can read the answered comment
     * now. The tracker is asked after every other read, just before the write: a comment can be restricted or deleted
     * while its answer waits. A tracker that cannot restrict a single comment asks nothing.
     *
     * @return the id of the written comment, or null when the readers are limited, not known, or the comment is gone. Then
     *     nothing was written and it must not be tried again. A fault that may pass is thrown, as for a comment.
     */
    default String reply(WorkIssueLocation issue, Reply reply) { return null; }

    /** Read-only recovery after an uncertain write. Absence never authorizes an automatic resend. */
    default String findComment(WorkIssueLocation issue, String text, String effectId) {
        throw new WorkSourceException("Comment recovery is unavailable");
    }
    default boolean transitionApplied(WorkIssueLocation issue, String transitionId, String effectId) {
        throw new WorkSourceException("Transition recovery is unavailable");
    }

    sealed interface Fetch {
        /** Whether the tracker refused this account the ticket. */
        default boolean accessLost() { return false; }

        record Found(WorkTicket ticket) implements Fetch {}
        /**
         * @param accessLost as {@link WorkSourceException#accessLost()}; false for an outage, a rate limit or a malformed answer
         * @param retryAt when the tracker takes requests again, or null when a rate limit was not the reason
         */
        record Unavailable(String reason, boolean accessLost, Instant retryAt) implements Fetch {
            public Unavailable(String reason) { this(reason, false, null); }
            public Unavailable(String reason, Instant retryAt) { this(reason, false, retryAt); }
        }
        /** Use only for confirmed deletion; a hidden issue or token outage is Unavailable. */
        record Deleted() implements Fetch {}
        /** Confirmed move; the workflow must explicitly re-admit under the destination policy. */
        record Transferred(WorkIssueLocation destination) implements Fetch {}
    }
}
