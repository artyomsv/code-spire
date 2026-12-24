package dev.codespire.worksource.jira;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.worksource.TicketTitle;
import dev.codespire.worksource.TrackerTime;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkSource.ListedIssue;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Set;

/** What a scan asks a Jira search, and what one listed issue says about its labels, its title and its last change. */
final class JiraListedIssues {
    /** Jira reads a JQL time in the account's own time zone, which can be 12 hours behind UTC, and it takes no zone. */
    private static final Duration ACCOUNT_ZONE_MARGIN = Duration.ofHours(12);
    private static final DateTimeFormatter JQL_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private JiraListedIssues() {}

    static String query(JiraWorkSource.Scope scope, Instant since) {
        String changed = since == null ? "" : " AND updated >= \"" + JQL_TIME.format(since.minus(ACCOUNT_ZONE_MARGIN)) + "\"";
        return "project = " + scope.projectId() + changed + " ORDER BY created ASC, key ASC";
    }

    /** The search names a time hours too early; the issue's own time, which has a zone, decides. A time it cannot read keeps it. */
    static boolean isOlder(JsonNode updated, Instant since) {
        if (since == null) return false;
        try { return time(updated).isBefore(since); }
        catch (DateTimeParseException unreadable) { return false; }
    }
    /** Jira writes a zone without a colon, which {@link Instant#parse} refuses. */
    static Instant time(JsonNode value) {
        return Instant.parse(value.asText().replaceFirst("([+-][0-9]{2})([0-9]{2})$", "$1:$2"));
    }
    /** Labels the search does not state in full are unknown, so the ticket itself is read. */
    static ListedIssue listed(WorkIssueLocation issue, JsonNode fields) {
        return labelled(issue, fields.path("labels")).titled(title(fields));
    }

    private static TicketTitle title(JsonNode fields) {
        JsonNode text = fields.path("summary");
        return text.isTextual() ? new TicketTitle(text.asText(), TrackerTime.parse(fields.path("updated").asText(""))) : null;
    }

    private static ListedIssue labelled(WorkIssueLocation issue, JsonNode labels) {
        if (!labels.isArray()) return ListedIssue.unknown(issue);
        Set<String> names = new HashSet<>();
        for (JsonNode label : labels)
            if (!label.isTextual() || label.asText().isBlank() || !names.add(label.asText())) return ListedIssue.unknown(issue);
        return ListedIssue.known(issue, names);
    }
}
