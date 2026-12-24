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
            return latest(new Run(base, head, run, attempt), check);
        } catch (RuntimeException unavailable) {
            // Includes transport failures and cancellation. The client preserves the interrupt flag.
            return RelatedFailures.INCOMPLETE;
        }
    }

    private record Run(String base, String head, String id, int attempt) {}
    private record Listing(List<JsonNode> rows, JsonNode current, List<RelatedJob> related, boolean complete) {}

    private RelatedFailures latest(Run run, FailedCheck check) {
        String path = run.base() + "/actions/runs/" + run.id() + "/jobs?filter=latest&per_page=" + PAGE_SIZE + "&page=";
        List<JsonNode> rows = pages(path);
        Listing listing = members(run, check, rows);
        if (listing == null) return RelatedFailures.INCOMPLETE;
        return proof(run, listing);
    }

    private Listing members(Run run, FailedCheck check, List<JsonNode> rows) {
        Set<String> jobs = new HashSet<>();
        Set<String> checks = new HashSet<>();
        List<RelatedJob> related = new ArrayList<>();
        JsonNode current = null;
        boolean complete = true;
        for (JsonNode row : rows) {
            String job = id(row, "id");
            if (job == null || !jobs.add(job)) return null;
            Member member = validate(run, row, checks);
            if (member.state() == Membership.INVALID) return null;
            if (member.state() == Membership.OLDER) continue;
            if (member.state() == Membership.INCOMPLETE) {
                complete = false;
                continue;
            }
            String annotation = member.annotation();
            if (job.equals(check.logRef())) {
                if (annotation.equals(check.runRef()) && failed(row)) current = row;
            } else if (failed(row)) {
                // Run membership alone says nothing about dependencies.
                related.add(new RelatedJob(row.path("name").asText(""), job, annotation, false));
            } else if (!knownStatus(row)) complete = false;
        }
        return current == null ? null : new Listing(rows, current, related, complete);
    }

    private static boolean knownStatus(JsonNode row) {
        return row.path("status").isTextual()
                && (!"completed".equals(row.path("status").textValue()) || row.path("conclusion").isTextual());
    }

    private enum Membership { CURRENT, OLDER, INCOMPLETE, INVALID }

    private record Member(Membership state, String annotation) {}

    private Member validate(Run run, JsonNode row, Set<String> checks) {
        if (!run.id().equals(id(row, "run_id")) || !run.head().equals(row.path("head_sha").textValue()))
            return new Member(Membership.INCOMPLETE, null);
        int number = attempt(row);
        if (number < 1 || number > run.attempt()) return new Member(Membership.INVALID, null);
        if (number < run.attempt()) return new Member(Membership.OLDER, null);
        String annotation = checkId(run.base(), row);
        if (annotation == null) return new Member(Membership.INCOMPLETE, null);
        return new Member(checks.add(annotation) ? Membership.CURRENT : Membership.INVALID, annotation);
    }

    private RelatedFailures proof(Run run, Listing listing) {
        List<RelatedJob> related = listing.related();
        if (!listing.complete() || related.isEmpty() || !listing.current().path("steps").isArray()
                || listing.rows().stream().anyMatch(row -> attempt(row) != run.attempt()))
            return new RelatedFailures(related, listing.complete());
        try {
            String definition = new GitHubRunDefinition(client, run.base(), run.head()).read(run.id(), run.attempt());
            if (definition == null) return new RelatedFailures(related, true);
            Set<String> causes = GitHubWorkflowSummary.causes(definition, listing.rows(), listing.current());
            return new RelatedFailures(related.stream().map(job -> new RelatedJob(job.name(), job.logRef(),
                    job.runRef(), causes.contains(job.logRef()))).toList(), true);
        } catch (RuntimeException unavailable) {
            // Membership remains valid even when the optional dependency proof cannot be obtained.
            return new RelatedFailures(related, true);
        }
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

    private String apiUrl(String path) {
        return client.baseUri + path;
    }

    /** Treat URLs only as evidence. Never issue a request to a URL from a response. */
    private String checkId(String base, JsonNode job) {
        String prefix = apiUrl(base + "/check-runs/");
        String url = job.path("check_run_url").asText("");
        if (!url.regionMatches(true, 0, prefix, 0, prefix.length())) return null;
        String ref = url.substring(prefix.length());
        if (job.has("url") && !apiUrl(base + "/actions/jobs/" + id(job, "id"))
                .equalsIgnoreCase(job.path("url").textValue())) return null;
        if (job.has("run_url") && !apiUrl(base + "/actions/runs/" + id(job, "run_id"))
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
