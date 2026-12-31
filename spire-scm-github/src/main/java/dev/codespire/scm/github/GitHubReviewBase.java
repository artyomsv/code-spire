package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.RepoRef;
import java.util.function.BiFunction;

/** Refresh the base of a REST check read only when a repair would need it. */
record GitHubReviewBase(BiFunction<RepoRef, String, String> lookup) {
    private static final System.Logger LOG = System.getLogger(GitHubReviewBase.class.getName());

    /** A repair needs the live branch even for a clean merge. Never keep the last push's sha on a missing ref. */
    JsonNode atBaseTip(RepoRef repo, JsonNode pull, CheckSummary counted) {
        boolean dirty = GitHubPullRequestLander.DIRTY.equals(pull.path("mergeable_state").asText());
        if (!"open".equals(pull.path("state").asText()) || !(pull.path("base") instanceof ObjectNode base)
                || !dirty && (counted == null || counted.failed().stream().noneMatch(FailedCheck::describedStatus))) return pull;
        String branch = base.path("ref").asText("");
        String tip = null;
        if (!branch.isBlank()) {
            try {
                tip = lookup.apply(repo, branch);
            } catch (GitHubApiException unavailable) {
                if (GitHubHeadChecks.lastingRefusal(unavailable)) throw unavailable;
                LOG.log(System.Logger.Level.WARNING, "Base ref lookup returned HTTP " + unavailable.status()
                        + ". Skipping repair until the live base can be read.");
            }
        }
        base.put("sha", tip == null ? "" : tip);
        return pull;
    }
}
