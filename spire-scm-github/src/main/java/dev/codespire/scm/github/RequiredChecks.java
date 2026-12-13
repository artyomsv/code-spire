package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * The checks a branch requires before a merge, and a summary over only those (the review waits for required checks,
 * docs/superpowers/plans/2026-12-13-review-waits-for-required-checks.md). GitHub keeps them in two places, read both:
 *
 * <ul>
 *   <li>rulesets: {@code GET /rules/branches/{branch}}, every page, rules of type {@code required_status_checks}
 *   (Metadata: read, which every token has);</li>
 *   <li>classic protection: {@code GET /branches/{branch}}, {@code protection.required_status_checks}, unless its
 *   enforcement is off (what a read-only token sees of it is in docs/UNVERIFIED.md).</li>
 * </ul>
 *
 * A 404 or a lasting 403 on either read is "none from that source"; a rate limit, a fault or a page past the cap fails
 * the read, which the caller reads again, so a short answer is never taken for "nothing required".
 */
final class RequiredChecks {

    static final int RULE_PAGES = 10;
    private static final int PAGE_SIZE = 100;
    private static final String REQUIRED_STATUS_CHECKS = "required_status_checks";
    private static final String ENFORCEMENT_OFF = "off";

    /** One required check: its name (a check run's name or a status context), and the app that must report it. */
    record Required(String context, Long appId) {
        /** A null, 0 or negative app id is "any source" (classic protection writes -1 for it). */
        boolean matches(String name, long reportingApp) {
            return context.equals(name) && (appId == null || appId <= 0 || appId == reportingApp);
        }

        /** A commit status carries no app id, so it is matched by its context alone (docs/UNVERIFIED.md). */
        boolean matchesStatus(String statusContext) {
            return context.equals(statusContext);
        }
    }

    private RequiredChecks() {
    }

    /** Every check {@code encodedBranch} requires, from both sources; empty when it requires none. */
    static Set<Required> read(GitHubClient client, String repoPath, String encodedBranch) {
        Set<Required> required = new LinkedHashSet<>(fromRules(client, repoPath, encodedBranch));
        required.addAll(fromProtection(client, repoPath, encodedBranch));
        return required;
    }

    private static List<Required> fromRules(GitHubClient client, String repoPath, String encodedBranch) {
        List<Required> required = new ArrayList<>();
        for (int page = 1; page <= RULE_PAGES; page++) {
            JsonNode rules;
            try {
                rules = client.getIdentityJson(repoPath + "/rules/branches/" + encodedBranch + "?per_page=" + PAGE_SIZE
                        + "&page=" + page);
            } catch (GitHubApiException failure) {
                if (page == 1 && GitHubHeadChecks.lastingRefusal(failure)) return List.of();
                throw failure;
            }
            if (!rules.isArray()) throw new IllegalStateException("The branch rules could not be read");
            for (JsonNode rule : rules) {
                if (REQUIRED_STATUS_CHECKS.equals(rule.path("type").asText(""))) {
                    rule.path("parameters").path(REQUIRED_STATUS_CHECKS).forEach(check -> required.add(new Required(
                            check.path("context").asText(""), appId(check.path("integration_id")))));
                }
            }
            if (rules.size() < PAGE_SIZE) return required;
        }
        throw new IllegalStateException("The branch rules ran past " + RULE_PAGES + " pages: not all were read");
    }

    private static List<Required> fromProtection(GitHubClient client, String repoPath, String encodedBranch) {
        JsonNode branch;
        try {
            branch = client.getIdentityJson(repoPath + "/branches/" + encodedBranch);
        } catch (GitHubApiException failure) {
            if (GitHubHeadChecks.lastingRefusal(failure)) return List.of();
            throw failure;
        }
        JsonNode checks = branch.path("protection").path(REQUIRED_STATUS_CHECKS);
        if (ENFORCEMENT_OFF.equals(checks.path("enforcement_level").asText(""))) return List.of();
        List<Required> required = new ArrayList<>();
        if (checks.path("checks").isArray() && !checks.path("checks").isEmpty()) {
            checks.path("checks").forEach(check -> required.add(new Required(check.path("context").asText(""),
                    appId(check.path("app_id")))));
        } else {
            checks.path("contexts").forEach(context -> required.add(new Required(context.asText(""), null)));
        }
        return required;
    }

    private static Long appId(JsonNode node) {
        return node.isIntegralNumber() ? node.asLong() : null;
    }

    /**
     * The head's checks counted over {@code required} only: a status or run that matches a requirement, reduced with
     * the whole summary's rules, and a requirement nothing reported yet counted as pending, as GitHub's merge box shows
     * it ("Expected"). A head not read to the end keeps the whole summary's marker, so it never reads green.
     */
    static CheckSummary summary(Set<Required> required, GitHubHeadChecks.Read read,
                                Function<JsonNode, List<String>> annotations) {
        ArrayNode statuses = JsonNodeFactory.instance.arrayNode();
        Set<String> reported = new HashSet<>();
        for (JsonNode status : read.statuses()) {
            String context = status.path("context").asText("");
            if (required.stream().anyMatch(check -> check.matchesStatus(context))) {
                statuses.add(status);
                reported.add(context);
            }
        }
        List<JsonNode> runs = new ArrayList<>();
        for (JsonNode run : read.runs()) {
            String name = run.path("name").asText("");
            long app = run.path("app").path("id").asLong(0);
            if (required.stream().anyMatch(check -> check.matches(name, app))) {
                runs.add(run);
                reported.add(name);
            }
        }
        CheckSummary reduced = GitHubCheckReduction.reduce(statuses, runs, annotations);
        int missing = (int) required.stream().map(Required::context).distinct().filter(c -> !reported.contains(c)).count();
        CheckSummary counted = missing == 0 ? reduced : new CheckSummary(
                GitHubCheckReduction.worse(reduced.state(), Checks.PENDING), reduced.done(), reduced.total() + missing,
                reduced.failed());
        return read.complete() ? counted : GitHubCheckReduction.incomplete(counted);
    }
}
