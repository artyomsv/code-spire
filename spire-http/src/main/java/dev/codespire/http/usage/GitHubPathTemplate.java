package dev.codespire.http.usage;

import java.util.Map;
import java.util.Set;

/**
 * A GitHub API path with its names removed, so a request type can be counted and shown.
 *
 * <p>Two rules, both by position. A segment is kept only when it is a known GitHub word, so an unknown path cannot
 * create unbounded types. And the segments that follow certain words are always names, whatever they say: the owner
 * and the repository after {@code repos}, a label after {@code labels}, a branch after {@code branches}. So a
 * repository called {@code issues} or a label called {@code comments} is a placeholder like any other.
 *
 * <p>One name can still be kept: a later part of a ref that holds a slash, when that part is itself a known word
 * (the branch {@code feature/issues} after {@code commits}). It is a word of this list, never free text.
 */
public final class GitHubPathTemplate {

    static final String PLACEHOLDER = "{}";
    /** Everything after this segment is a file path of any depth: one placeholder. */
    private static final String FILE_PATH_PARENT = "contents";

    private static final Set<String> KNOWN = Set.of(
            "repos", "user", "users", "orgs", "graphql", "rate_limit", "search", "installation", "repositories",
            "issues", "pulls", "comments", "reviews", "replies", "dismissals", "requested_reviewers", "timeline",
            "events", "reactions", "assignees", "milestones", "labels", "files", "merge", "commits", "compare",
            "status", "statuses", "check-runs", "check-suites", "annotations", "actions", "runs", "jobs", "logs", "rerun-failed-jobs",
            "contents", "git", "refs", "heads", "tags", "trees", "blobs", "branches", "protection", "rules",
            "rulesets", "collaborators", "permission", "code-scanning", "alerts", "hooks", "teams", "members");

    /** How many segments after a word are names, never words. */
    private static final Map<String, Integer> NAMES_AFTER = Map.ofEntries(
            Map.entry("repos", 2), Map.entry("users", 1), Map.entry("orgs", 1), Map.entry("labels", 1),
            Map.entry("branches", 1), Map.entry("heads", 1), Map.entry("tags", 1), Map.entry("commits", 1),
            Map.entry("compare", 1), Map.entry("collaborators", 1), Map.entry("teams", 1), Map.entry("members", 1));

    private GitHubPathTemplate() {
    }

    public static String of(String path) {
        StringBuilder template = new StringBuilder();
        int namesLeft = 0;
        for (String segment : withoutQuery(path == null ? "" : path).split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            boolean word = namesLeft == 0 && KNOWN.contains(segment);
            template.append('/').append(word ? segment : PLACEHOLDER);
            if (word && FILE_PATH_PARENT.equals(segment)) {
                return template.append('/').append(PLACEHOLDER).toString();
            }
            namesLeft = word ? NAMES_AFTER.getOrDefault(segment, 0) : Math.max(0, namesLeft - 1);
        }
        return template.isEmpty() ? "/" : template.toString();
    }

    private static String withoutQuery(String path) {
        int query = path.indexOf('?');
        return query < 0 ? path : path.substring(0, query);
    }
}
