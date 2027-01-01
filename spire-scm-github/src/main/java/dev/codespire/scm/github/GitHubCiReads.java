package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScanningAlert;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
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

    /** Provider-assigned slug of the Actions app. */
    static final String ACTIONS_APP = "github-actions";

    /** An Actions job page; group 1 is the job id. */
    private static final Pattern JOB_PAGE = Pattern.compile("/actions/runs/[0-9]+/jobs?/([0-9]{1,20})(?:[/?#]|$)");

    /** The forge's own number, the only thing that may reach a URL path from a handle. */
    private static final Pattern ID = Pattern.compile("[0-9]{1,20}");

    private final GitHubClient client;

    /** The path the runner gives its own annotations, such as the exit code: no place in the code. */
    private static final String RUNNER = ".github";

    GitHubCiReads(GitHubClient client) {
        this.client = client;
    }

    /** {@code GET /commits/{sha}/check-runs}: the newest run of each check, paged, each name once. */
    List<CheckRun> checkRuns(RepoRef repo, String commit) {
        String base = commitPath(repo, commit);
        List<CheckRun> runs = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        for (int page = 1; page <= MAX_CHECK_PAGES; page++) {
            JsonNode body = client.getJson(base + "/check-runs?filter=latest&per_page=" + PAGE_SIZE + "&page=" + page);
            JsonNode list = body == null ? null : body.path("check_runs");
            if (list == null || !list.isArray() || list.isEmpty()) {
                break;
            }
            for (JsonNode run : list) {
                String name = run.path("name").asText("");
                if (name.isEmpty() || !names.add(name)) {
                    continue;
                }
                runs.add(new CheckRun(name, conclusion(run), logRef(run)));
            }
            if (list.size() < PAGE_SIZE) {
                break;
            }
        }
        return runs;
    }

    /**
     * {@code GET /commits/{sha}/status}: the commit statuses an older integration writes, each name once. A separate
     * read from the check runs, under its own permission (review of PR #493).
     */
    List<CheckRun> statuses(RepoRef repo, String commit) {
        JsonNode status = client.getJson(commitPath(repo, commit) + "/status?per_page=" + PAGE_SIZE);
        List<CheckRun> statuses = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        for (JsonNode entry : status == null ? List.<JsonNode>of() : iterable(status.path("statuses"))) {
            String name = entry.path("context").asText("");
            if (!name.isEmpty() && names.add(name)) {
                statuses.add(new CheckRun(name, entry.path("state").asText("pending").toLowerCase(Locale.ROOT), null));
            }
        }
        return statuses;
    }

    /** The end of an Actions job's log: {@code GET /actions/jobs/{id}/logs}, a redirect to the log's storage. */
    LogTail logTail(RepoRef repo, CheckRun check, int maxBytes) {
        GitHubLogDownload download = logDownload(repo, check);
        return download == null ? null : download.read(maxBytes);
    }

    <T> CheckLogStream.Result<T> stream(CheckLogStream.Request request, Supplier<CheckLogStream.Attempt<T>> attempts) {
        GitHubLogDownload download = logDownload(request.repo(), request.check());
        return download == null ? CheckLogStream.Result.unavailable() : download.stream(request.maxBytes(), attempts);
    }

    private GitHubLogDownload logDownload(RepoRef repo, CheckRun check) {
        String ref = check.logRef();
        if (ref == null || !ID.matcher(ref).matches()) return null;
        String path = "/repos/" + repo.full() + "/actions/jobs/" + ref + "/logs";
        return new GitHubLogDownload(client, path,
                new GitHubLogDownload.Limits(BodyTail.DEADLINE, BodyTail.BODY_LIMIT), ref);
    }

    /**
     * {@code GET /check-runs/{id}/annotations}: the failures among the first {@value #PAGE_SIZE}. A warning, such as a
     * linter's or the runner's own, is not why the check failed. An answer that is not a list, and a full page without a
     * failed place when more may follow, throw: "read, and nothing named" would be untrue.
     */
    List<CheckAnnotation> annotations(RepoRef repo, String runRef) {
        if (runRef == null || !ID.matcher(runRef).matches()) {
            return List.of();
        }
        String path = "/repos/" + repo.full() + "/check-runs/" + runRef + "/annotations?per_page=" + PAGE_SIZE;
        JsonNode rows = client.getJson(path);
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException("GitHub API GET " + path + " did not answer with a list");
        }
        List<CheckAnnotation> places = new ArrayList<>();
        for (JsonNode row : rows) {
            if ("failure".equals(row.path("annotation_level").asText(""))) {
                places.add(new CheckAnnotation(row.path("path").asText(""), row.path("start_line").asInt(0)));
            }
        }
        if (rows.size() >= PAGE_SIZE && places.stream().allMatch(place -> RUNNER.equals(place.path()))) {
            throw new IllegalStateException("GitHub API GET " + path + " filled its page without a failed place");
        }
        return places;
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
    static String logRef(JsonNode run) {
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
