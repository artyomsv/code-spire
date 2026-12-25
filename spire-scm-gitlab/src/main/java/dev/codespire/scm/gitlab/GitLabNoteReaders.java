package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Who can read a GitLab note. An internal note is for project members only, and a note on a confidential issue for its
 * readers only. GitLab names both {@code confidential_note} in {@code event_type}, while {@code object_kind} stays
 * {@code note}.
 */
public final class GitLabNoteReaders {
    private GitLabNoteReaders() {}

    /**
     * Whether everyone who can read the issue or the merge request can read the note. A delivery that does not name an
     * ordinary note is taken as restricted.
     *
     * @param delivery the whole verified note delivery
     */
    public static boolean unrestricted(JsonNode delivery) {
        JsonNode note = delivery.path("object_attributes");
        return "note".equals(delivery.path("event_type").asText())
                && !note.path("internal").asBoolean(false) && !note.path("confidential").asBoolean(false);
    }
}
