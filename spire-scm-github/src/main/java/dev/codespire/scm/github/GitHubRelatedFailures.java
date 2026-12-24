package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.DiffSource.RelatedJob;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Metadata only. The check run, Actions job and workflow run have independent identities. */
final class GitHubRelatedFailures {
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,19}");
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 3;
    private final GitHubClient client;

    GitHubRelatedFailures(GitHubClient client) {
        this.client = client;
    }

    RelatedFailures read(RepoRef repo, String head, FailedCheck check) {
        if (!"failure".equals(check.conclusion()) || (check.runRef() == null && check.logRef() == null)) {
            return RelatedFailures.NONE;
        }
        if (head == null || head.isBlank() || !valid(check.runRef())) return RelatedFailures.INCOMPLETE;
        String base = "/repos/" + repo.full();
        try {
            JsonNode origin = client.getIdentityJson(base + "/check-runs/" + check.runRef());
            if (!check.runRef().equals(id(origin, "id")) || !failed(origin)
                    || !head.equals(origin.path("head_sha").textValue())) return RelatedFailures.INCOMPLETE;
            String app = origin.path("app").path("slug").textValue();
            if (app == null || app.isBlank()) return RelatedFailures.INCOMPLETE;
            if (!GitHubCiReads.ACTIONS_APP.equals(app)) return RelatedFailures.NONE;
            if (!valid(check.logRef())) return RelatedFailures.INCOMPLETE;

            JsonNode job = client.getIdentityJson(base + "/actions/jobs/" + check.logRef());
            String run = id(job, "run_id");
            int attempt = attempt(job);
            if (run == null || attempt < 1 || !failed(job) || !head.equals(job.path("head_sha").textValue())
                    || !check.logRef().equals(id(job, "id"))
                    || !check.runRef().equals(checkId(base, job))) return RelatedFailures.INCOMPLETE;
            return latest(base, head, check, run, attempt);
        } catch (RuntimeException unavailable) {
            // Includes transport failures and cancellation. The client preserves the interrupt flag.
            return RelatedFailures.INCOMPLETE;
        }
    }

    private RelatedFailures latest(String base, String head, FailedCheck check, String run, int attempt) {
        String path = base + "/actions/runs/" + run + "/jobs?filter=latest&per_page=" + PAGE_SIZE + "&page=";
        List<JsonNode> rows = pages(path);
        if (rows.isEmpty()) return RelatedFailures.INCOMPLETE;
        Set<String> jobs = new HashSet<>();
        Set<String> checks = new HashSet<>();
        List<RelatedJob> related = new ArrayList<>();
        boolean current = false;
        boolean complete = true;
        for (JsonNode row : rows) {
            String job = id(row, "id");
            if (job == null || !jobs.add(job)) return RelatedFailures.INCOMPLETE;
            if (!run.equals(id(row, "run_id")) || !head.equals(row.path("head_sha").textValue())) {
                complete = false;
                continue;
            }
            int number = attempt(row);
            if (number < 1 || number > attempt) return RelatedFailures.INCOMPLETE;
            if (number < attempt) continue;
            String annotation = checkId(base, row);
            if (annotation == null) {
                complete = false;
                continue;
            }
            if (!checks.add(annotation)) return RelatedFailures.INCOMPLETE;
            if (job.equals(check.logRef())) {
                current = annotation.equals(check.runRef()) && failed(row);
            } else if (failed(row)) {
                // Run membership alone says nothing about dependencies.
                related.add(new RelatedJob(row.path("name").asText(""), job, annotation, false));
            } else if (!row.path("status").isTextual()
                    || "completed".equals(row.path("status").textValue()) && !row.path("conclusion").isTextual()) {
                complete = false;
            }
        }
        return current ? new RelatedFailures(related, complete) : RelatedFailures.INCOMPLETE;
    }

    /** The original must appear in a stable, fully enumerated latest listing before any job can be used. */
    private List<JsonNode> pages(String path) {
        List<JsonNode> jobs = new ArrayList<>();
        int total = -1;
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode body = client.getIdentityJson(path + page);
            JsonNode count = body.path("total_count");
            JsonNode rows = body.path("jobs");
            if (!count.isIntegralNumber() || !count.canConvertToInt() || count.intValue() < 1
                    || count.intValue() > PAGE_SIZE * MAX_PAGES || (total != -1 && total != count.intValue())
                    || !rows.isArray() || rows.size() != Math.min(PAGE_SIZE, count.intValue() - jobs.size())) {
                return List.of();
            }
            total = count.intValue();
            rows.forEach(jobs::add);
            if (jobs.size() == total) return jobs;
        }
        return List.of();
    }

    private static int attempt(JsonNode row) {
        JsonNode value = row.path("run_attempt");
        return value.isIntegralNumber() && value.canConvertToInt() ? value.intValue() : 0;
    }

    /** Treat URLs only as evidence. Never issue a request to a URL from a response. */
    private String checkId(String base, JsonNode job) {
        String prefix = client.apiUrl(base + "/check-runs/");
        String url = job.path("check_run_url").asText("");
        if (!url.regionMatches(true, 0, prefix, 0, prefix.length())) return null;
        String ref = url.substring(prefix.length());
        if (job.has("url") && !client.apiUrl(base + "/actions/jobs/" + id(job, "id"))
                .equalsIgnoreCase(job.path("url").textValue())) return null;
        if (job.has("run_url") && !client.apiUrl(base + "/actions/runs/" + id(job, "run_id"))
                .equalsIgnoreCase(job.path("run_url").textValue())) return null;
        return valid(ref) ? ref : null;
    }

    private static boolean failed(JsonNode row) {
        return "completed".equals(row.path("status").textValue()) && "failure".equals(row.path("conclusion").textValue());
    }

    private static String id(JsonNode row, String field) {
        JsonNode value = row.path(field);
        return value.isIntegralNumber() && valid(value.asText()) ? value.asText() : null;
    }

    private static boolean valid(String value) {
        return value != null && ID.matcher(value).matches();
    }
}
