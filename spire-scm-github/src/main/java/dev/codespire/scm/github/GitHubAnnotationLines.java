package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/** The annotations of a check run as lines of {@code path:line: message}. */
final class GitHubAnnotationLines {
    private GitHubAnnotationLines() {
    }

    static List<String> of(JsonNode rows) {
        List<String> lines = new ArrayList<>();
        if (!rows.isArray()) return lines;
        for (JsonNode row : rows) {
            lines.add(row.path("path").asText("") + ":" + row.path("start_line").asText("") + ": "
                    + row.path("message").asText(""));
        }
        return lines;
    }
}
