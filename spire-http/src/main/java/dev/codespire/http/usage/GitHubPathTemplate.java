package dev.codespire.http.usage;

import java.util.Set;

/**
 * A GitHub API path with every name removed, so a request type can be counted and shown. It keeps a path segment
 * only when the segment is a known GitHub word: an unknown path can then never create unbounded types, and a
 * repository, branch, file or label name can never reach a counter.
 */
public final class GitHubPathTemplate {

    static final String PLACEHOLDER = "{}";
    /** Everything after this segment is a file path of any depth: one placeholder. */
    private static final String FILE_PATH_PARENT = "contents";

    private static final Set<String> KNOWN = Set.of(
            "repos", "user", "users", "orgs", "graphql", "rate_limit", "search", "installation", "repositories",
            "issues", "pulls", "comments", "reviews", "replies", "dismissals", "requested_reviewers", "timeline",
            "events", "reactions", "assignees", "milestones", "labels", "files", "merge", "commits", "compare",
            "status", "statuses", "check-runs", "check-suites", "annotations", "actions", "runs", "jobs", "logs",
            "contents", "git", "refs", "heads", "tags", "trees", "blobs", "branches", "protection", "rules",
            "rulesets", "collaborators", "permission", "code-scanning", "alerts", "hooks", "teams", "members");

    private GitHubPathTemplate() {
    }

    public static String of(String path) {
        String bare = withoutQuery(path == null ? "" : path);
        StringBuilder template = new StringBuilder();
        for (String segment : bare.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            boolean known = KNOWN.contains(segment);
            template.append('/').append(known ? segment : PLACEHOLDER);
            if (known && FILE_PATH_PARENT.equals(segment)) {
                return bare.endsWith("/" + FILE_PATH_PARENT) ? template.toString()
                        : template.append('/').append(PLACEHOLDER).toString();
            }
        }
        return template.isEmpty() ? "/" : template.toString();
    }

    private static String withoutQuery(String path) {
        int query = path.indexOf('?');
        return query < 0 ? path : path.substring(0, query);
    }
}
