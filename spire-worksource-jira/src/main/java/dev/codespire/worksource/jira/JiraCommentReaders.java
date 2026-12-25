package dev.codespire.worksource.jira;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.context.jira.JiraClient;
import dev.codespire.http.AccessLost;
import dev.codespire.worksource.WorkSourceException;

/** Who can read a Jira comment. Its author can restrict it at any time after it was written. */
final class JiraCommentReaders {
    private JiraCommentReaders() {}

    /**
     * Whether everyone who can read the issue can read the comment. Jira names the role or group of a restricted comment in
     * {@code visibility} and leaves the field out for any other. An internal comment of a service project has none, and
     * {@code jsdPublic} false.
     */
    static boolean unrestricted(JsonNode comment) {
        JsonNode shown = comment.path("jsdPublic");
        return !comment.hasNonNull("visibility") && (shown.isMissingNode() || shown.isBoolean() && shown.booleanValue());
    }

    /**
     * The same, read from Jira now. A comment that is deleted or refused is not readable by everyone; a fault that may pass
     * is thrown.
     */
    static boolean unrestrictedNow(JiraClient client, String issuePath, String commentId) {
        if (commentId == null || !commentId.matches("[1-9][0-9]*")) return false;
        JsonNode comment;
        try { comment = client.getEvidence(issuePath + "/comment/" + commentId).body(); }
        catch (RuntimeException failure) {
            if (AccessLost.ofTickets(failure)) return false;
            throw new WorkSourceException("The readers of the comment could not be read; no write was sent.");
        }
        return commentId.equals(comment.path("id").asText()) && unrestricted(comment);
    }
}
