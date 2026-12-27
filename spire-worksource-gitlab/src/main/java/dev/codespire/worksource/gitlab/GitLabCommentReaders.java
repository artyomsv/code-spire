package dev.codespire.worksource.gitlab;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.context.gitlab.GitLabIssueClient;
import dev.codespire.http.AccessLost;
import dev.codespire.worksource.WorkSourceException;

/** Who can read a note on a GitLab issue now. */
final class GitLabCommentReaders {
    private GitLabCommentReaders() {}

    /**
     * Whether the note is an ordinary one on an issue that is not confidential, as {@code GitLabNoteReaders} asks of a
     * delivery. A note that is deleted or refused is not; a fault that may pass is thrown.
     */
    static boolean unrestrictedNow(GitLabIssueClient client, String issuePath, String noteId) {
        if (noteId == null || !noteId.matches("[1-9][0-9]*")) return false;
        try {
            JsonNode confidential = client.getEvidence(issuePath).body().path("confidential");
            if (!confidential.isBoolean() || confidential.booleanValue()) return false;
            JsonNode note = client.getEvidence(issuePath + "/notes/" + noteId).body();
            return noteId.equals(note.path("id").asText()) && ordinary(note);
        } catch (RuntimeException failure) {
            if (AccessLost.ofTickets(failure)) return false;
            throw new WorkSourceException("The readers of the note could not be read; no write was sent.");
        }
    }

    /** An older GitLab says {@code confidential} only. A note that says neither is not known to be open. */
    private static boolean ordinary(JsonNode note) {
        JsonNode internal = note.path("internal"), confidential = note.path("confidential");
        return (internal.isBoolean() || confidential.isBoolean())
                && !internal.asBoolean(false) && !confidential.asBoolean(false);
    }
}
