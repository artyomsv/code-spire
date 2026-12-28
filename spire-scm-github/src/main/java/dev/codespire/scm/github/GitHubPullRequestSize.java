package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.PullRequestHeading;
import dev.codespire.contract.port.PullRequestLander.Size;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.stream.Stream;

/** The size and the heading of a pull request, from the same answer as its state, so they cost no request. */
final class GitHubPullRequestSize {
    private GitHubPullRequestSize() {
    }

    /** Null when a count is missing: a part of a size would read as a whole one. */
    static Size of(JsonNode pull) {
        boolean whole = Stream.of("additions", "deletions", "changed_files", "commits").allMatch(name -> pull.path(name).isInt());
        if (!whole) return null;
        return new Size(pull.path("additions").asInt(), pull.path("deletions").asInt(), pull.path("changed_files").asInt(),
                pull.path("commits").asInt(), instant(pull.path("created_at").asText("")));
    }

    static PullRequestHeading headingOf(JsonNode pull) {
        return new PullRequestHeading(pull.path("title").textValue(), instant(pull.path("merged_at").asText("")));
    }

    private static Instant instant(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException unreadable) {
            return null;
        }
    }
}
