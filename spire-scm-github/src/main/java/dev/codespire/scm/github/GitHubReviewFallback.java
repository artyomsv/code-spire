package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.scm.github.GitHubRequirementMatch.Reported;
import dev.codespire.scm.github.GitHubRequiredContexts.Required;

import java.util.ArrayList;
import java.util.List;

/**
 * The review wait's checks when GitHub refuses the rollup query for good: the REST read's statuses and runs
 * ({@link GitHubHeadChecks}), with the target branch's requirements read as the rollup path reads them. A requirement
 * no reported check meets is counted pending and named, so a green REST read never starts a review before a required
 * check reports (review of PR artyomsv/code-spire#630). The REST read carries no {@code isRequired} flag: in
 * {@code REQUIRED} a check counts when it meets a requirement of the branch.
 */
final class GitHubReviewFallback {

    /** What a complete REST read counts: the statuses (each missing requirement among them as pending) and runs. */
    record Counted(ArrayNode statuses, List<JsonNode> runs, CheckScope set, List<String> missing) {
    }

    /** The pull request's repository and target branch, and the set the repository counts. */
    record Ask(RepoRef repo, String branch, CheckScope scope) {
    }

    private GitHubReviewFallback() {
    }

    /** {@code checks} must be complete: an incomplete read decides nothing, so its branch is not asked. */
    static Counted count(GitHubClient client, Ask ask, GitHubHeadChecks.Read checks) {
        List<Required> requirements = GitHubRequiredContexts.of(client, ask.repo(), ask.branch());
        CheckScope set = ask.scope() == CheckScope.REQUIRED && !requirements.isEmpty()
                ? CheckScope.REQUIRED : CheckScope.ALL;
        ArrayNode statuses = JsonNodeFactory.instance.arrayNode();
        List<JsonNode> runs = new ArrayList<>();
        List<Reported> reported = new ArrayList<>();
        for (JsonNode status : checks.statuses()) {
            Reported check = new Reported(status.path("context").asText(""), null, false);
            requireNoPin(check, requirements);
            reported.add(check);
            if (counts(set, check, requirements)) statuses.add(status);
        }
        for (JsonNode run : checks.runs()) {
            JsonNode app = run.path("app").path("id");
            Long appId = app.isIntegralNumber() ? app.asLong() : null;
            Reported check = new Reported(run.path("name").asText(""), appId, false);
            reported.add(check);
            if (counts(set, check, requirements)) runs.add(run);
        }
        List<String> missing = GitHubRequirementMatch.labels(GitHubRequirementMatch.unmet(requirements, reported));
        GitHubRequirementMatch.addPending(statuses, missing);
        return new Counted(statuses, runs, set, missing);
    }

    /**
     * The REST read names no app for a commit status and carries no {@code isRequired} flag, so nothing says whether a
     * status meets a pin on its name: unreadable, never "missing" (review of PR artyomsv/code-spire#630).
     */
    private static void requireNoPin(Reported status, List<Required> requirements) {
        if (GitHubRequirementMatch.pinsOn(status.name(), requirements) > 0) {
            throw new GitHubRequiredContexts.Unreadable("A commit status cannot show the app a required check pins");
        }
    }

    private static boolean counts(CheckScope set, Reported check, List<Required> requirements) {
        return set == CheckScope.ALL || requirements.stream().anyMatch(r -> GitHubRequirementMatch.meets(check, r));
    }
}
