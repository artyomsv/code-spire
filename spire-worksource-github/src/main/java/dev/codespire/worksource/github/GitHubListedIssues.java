package dev.codespire.worksource.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkSource.ListedIssue;
import dev.codespire.worksource.WorkSourceException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

final class GitHubListedIssues {
    private GitHubListedIssues() {}

    static List<ListedIssue> parse(JsonNode body, Function<JsonNode, WorkIssueLocation> location) {
        if (!body.isArray()) throw new WorkSourceException("Malformed issue listing.");
        List<ListedIssue> candidates = new ArrayList<>();
        for (JsonNode issue : body) {
            if (issue.has("pull_request")) continue;
            JsonNode title = issue.path("title");
            candidates.add(listed(location.apply(issue), issue.path("labels")).titled(title.isTextual() ? title.asText() : null));
        }
        return candidates;
    }

    private static ListedIssue listed(WorkIssueLocation issue, JsonNode labels) {
        if (!labels.isArray()) return ListedIssue.unknown(issue);
        Set<String> names = new HashSet<>();
        for (JsonNode label : labels) {
            JsonNode name = label.isTextual() ? label : label.path("name");
            if (!name.isTextual() || name.asText().isBlank() || !names.add(name.asText()))
                return ListedIssue.unknown(issue);
        }
        return ListedIssue.known(issue, names);
    }
}
