package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScanningAlert;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The CI state and code scanning alerts a review reads on GitHub (review quality increment 6a), apart from
 * {@link GitHubDiffSource}'s diff reads. Every read uses the reviewer's credential; a refusal propagates as
 * {@link GitHubApiException} so the caller can name the missing permission.
 */
final class GitHubCiReads {

    /** Check-run pages read per commit; past 300 checks the rest are left out. */
    static final int MAX_CHECK_PAGES = 3;

    private static final int PAGE_SIZE = 100;

    /** The app whose check runs are GitHub Actions jobs: their id is the job id, and the job has a log. */
    private static final String ACTIONS_APP = "github-actions";

    /** An Actions job page; group 1 is the job id. */
    private static final Pattern JOB_PAGE = Pattern.compile("/actions/runs/[0-9]+/jobs?/([0-9]{1,20})(?:[/?#]|$)");

    private final GitHubClient client;

    GitHubCiReads(GitHubClient client) {
        this.client = client;
    }

    /** {@code GET /commits/{sha}/check-runs}: the newest run of each check, paged, each name once. */
    List<CheckRun> checkRuns(RepoRef repo, String commit, boolean complete) {
        String base = commitPath(repo, commit);
        Map<String, JsonNode> runs = new LinkedHashMap<>();
        int total = 0;
        for (int page = 1; page <= MAX_CHECK_PAGES; page++) {
            JsonNode body = client.getJson(base + "/check-runs?filter=latest&per_page=" + PAGE_SIZE + "&page=" + page);
            JsonNode list = body == null ? null : body.path("check_runs");
            if (complete) {
                if (list == null || !list.isArray()) throw new IllegalStateException("Missing check runs");
                total = Math.max(total, body.path("total_count").asInt(0));
                int read = (page - 1) * PAGE_SIZE + list.size();
                if ((list.size() < PAGE_SIZE || page == MAX_CHECK_PAGES) && (read < total
                        || (list.size() == PAGE_SIZE && page == MAX_CHECK_PAGES && total == 0)))
                    throw new IllegalStateException("Incomplete check runs");
            }
            if (list == null || !list.isArray() || list.isEmpty()) {
                break;
            }
            for (JsonNode run : list) {
                String name = run.path("name").asText("");
                keepLatest(runs, name, run, complete);
            }
            if (list.size() < PAGE_SIZE) {
                break;
            }
        }
        return runs.entrySet().stream().map(entry -> new CheckRun(entry.getKey(), conclusion(entry.getValue()),
                logRef(entry.getValue()))).toList();
    }

    /**
     * {@code GET /commits/{sha}/status}: the commit statuses an older integration writes, each name once. A separate
     * read from the check runs, under its own permission (review of PR #493).
     */
    List<CheckRun> statuses(RepoRef repo, String commit, boolean complete) {
        JsonNode status = client.getJson(commitPath(repo, commit) + "/status?per_page=" + PAGE_SIZE);
        if (complete && (status == null || !status.path("statuses").isArray()
                || status.path("total_count").asInt(0) > status.path("statuses").size()
                || (!status.has("total_count") && status.path("statuses").size() >= PAGE_SIZE)))
            throw new IllegalStateException("Incomplete commit statuses");
        Map<String, JsonNode> statuses = new LinkedHashMap<>();
        for (JsonNode entry : status == null ? List.<JsonNode>of() : iterable(status.path("statuses"))) {
            String name = entry.path("context").asText("");
            keepLatest(statuses, name, entry, complete);
        }
        return statuses.entrySet().stream().map(entry -> new CheckRun(entry.getKey(),
                entry.getValue().path("state").asText("pending").toLowerCase(Locale.ROOT), null)).toList();
    }

    /** Preserve review context's first result. For repair, compare creation ids across pages before filtering. */
    private static void keepLatest(Map<String, JsonNode> rows, String name, JsonNode row, boolean complete) {
        if (name.isBlank()) {
            if (complete) throw new IllegalStateException("Unnamed check");
            return;
        }
        rows.merge(name, row, (first, next) -> complete && next.path("id").asLong() > first.path("id").asLong()
                ? next : first);
    }

    /** The end of an Actions job's log: {@code GET /actions/jobs/{id}/logs}, a redirect to the log's storage. */
    LogTail logTail(RepoRef repo, CheckRun check, int maxBytes) {
        String ref = check.logRef();
        if (ref == null || !ref.matches("[0-9]{1,20}")) {
            return null;
        }
        GitHubClient.Tail tail = client.getTail("/repos/" + repo.full() + "/actions/jobs/" + ref + "/logs", maxBytes);
        return new LogTail(tail.text(), tail.reachedEnd());
    }

    private static String commitPath(RepoRef repo, String commit) {
        return "/repos/" + repo.full() + "/commits/" + GitHubDiffSource.encodedPath(commit);
    }

    /**
     * {@code GET /code-scanning/alerts?ref=refs/pull/N/merge&state=open}: one page of 100. A 404 is a repository
     * with no code scanning, or no analysis of this pull request yet: no alerts, not an error.
     */
    List<ScanningAlert> alerts(RepoRef repo, long prId) {
        JsonNode body;
        try {
            body = client.getJson("/repos/" + repo.full() + "/code-scanning/alerts?ref=refs%2Fpull%2F" + prId
                    + "%2Fmerge&state=open&per_page=" + PAGE_SIZE);
        } catch (GitHubApiException e) {
            if (e.isNotFound()) {
                return List.of();
            }
            throw e;
        }
        List<ScanningAlert> alerts = new ArrayList<>();
        for (JsonNode alert : body == null ? List.<JsonNode>of() : iterable(body)) {
            JsonNode instance = alert.path("most_recent_instance");
            JsonNode location = instance.path("location");
            String path = location.path("path").asText("");
            if (path.isEmpty()) {
                continue;
            }
            JsonNode rule = alert.path("rule");
            String severity = rule.path("security_severity_level").asText("");
            if (severity.isEmpty()) {
                severity = rule.path("severity").asText("");
            }
            alerts.add(new ScanningAlert(alert.path("tool").path("name").asText(""), rule.path("id").asText(""),
                    severity.isEmpty() ? null : severity, path, location.path("start_line").asInt(0),
                    instance.path("message").path("text").asText(rule.path("description").asText(""))));
        }
        return alerts;
    }

    private static String conclusion(JsonNode run) {
        String status = run.path("status").asText("");
        if (!"completed".equals(status)) {
            return status.isEmpty() ? "pending" : status;
        }
        return run.path("conclusion").asText("neutral").toLowerCase(Locale.ROOT);
    }

    /**
     * The Actions job id, read from the job page the check run links to ({@code .../actions/runs/<run>/job/<job>}).
     * The check run's own id is a Checks API id; GitHub does not promise it equals the job id the log endpoint takes
     * (review of PR #493). No such link, no log.
     */
    private static String logRef(JsonNode run) {
        if (!ACTIONS_APP.equals(run.path("app").path("slug").asText(""))) {
            return null;
        }
        Matcher job = JOB_PAGE.matcher(run.path("details_url").asText(""));
        return job.find() ? job.group(1) : null;
    }

    private static Iterable<JsonNode> iterable(JsonNode node) {
        return node != null && node.isArray() ? node : List.of();
    }
}
