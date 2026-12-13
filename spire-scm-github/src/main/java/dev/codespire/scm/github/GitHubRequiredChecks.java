package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The head's checks that GitHub itself marks required for the pull request ({@code isRequired(pullRequestNumber:)} on
 * each check of the commit's status rollup), reduced like the whole summary. GitHub applies its own rulesets, app
 * pins, required workflows and classic protection, so nothing here copies those rules (review of PR
 * artyomsv/code-spire#544). Null when it marks none required: then every check counts, as before.
 *
 * <p>A required check that has reported nothing is not in the rollup, so it is not waited for, as before this change
 * (docs/UNVERIFIED.md). A rollup past {@link #PAGES} pages is incomplete and never reads green. No annotation or
 * workflow read is made: the wait needs the state only.
 */
final class GitHubRequiredChecks {

    static final int PAGES = 10;
    private static final String EXPECTED = "EXPECTED";
    private static final String QUERY = """
            query($owner: String!, $name: String!, $oid: GitObjectID!, $number: Int!, $after: String) {
              repository(owner: $owner, name: $name) {
                object(oid: $oid) {
                  ... on Commit {
                    statusCheckRollup {
                      contexts(first: 100, after: $after) {
                        pageInfo { hasNextPage endCursor }
                        nodes {
                          __typename
                          ... on CheckRun { name status conclusion isRequired(pullRequestNumber: $number) }
                          ... on StatusContext { context state isRequired(pullRequestNumber: $number) }
                        }
                      }
                    }
                  }
                }
              }
            }""";

    private GitHubRequiredChecks() {
    }

    static CheckSummary summary(GitHubClient client, RepoRef repo, long pullRequest, String head) {
        ArrayNode statuses = JsonNodeFactory.instance.arrayNode();
        List<JsonNode> runs = new ArrayList<>();
        String after = null;
        for (int page = 1; page <= PAGES; page++) {
            JsonNode contexts = client.postGraphQl(QUERY, variables(repo, pullRequest, head, after))
                    .path("repository").path("object").path("statusCheckRollup").path("contexts");
            contexts.path("nodes").forEach(node -> keepRequired(node, statuses, runs));
            if (!contexts.path("pageInfo").path("hasNextPage").asBoolean(false)) {
                return statuses.isEmpty() && runs.isEmpty() ? null : GitHubCheckReduction.reduce(statuses, runs);
            }
            after = contexts.path("pageInfo").path("endCursor").asText();
        }
        return GitHubCheckReduction.incomplete(GitHubCheckReduction.reduce(statuses, runs));
    }

    private static Map<String, Object> variables(RepoRef repo, long pullRequest, String head, String after) {
        Map<String, Object> variables = new HashMap<>();
        variables.put("owner", repo.workspace());
        variables.put("name", repo.slug());
        variables.put("oid", head);
        variables.put("number", pullRequest);
        variables.put("after", after);
        return variables;
    }

    /** A required node in the REST shape the reduction reads: lower-case states, EXPECTED as pending. */
    private static void keepRequired(JsonNode node, ArrayNode statuses, List<JsonNode> runs) {
        if (!node.path("isRequired").asBoolean(false)) {
            return;
        }
        if ("StatusContext".equals(node.path("__typename").asText(""))) {
            String state = node.path("state").asText("");
            statuses.addObject().put("context", node.path("context").asText(""))
                    .put("state", EXPECTED.equals(state) ? "pending" : lower(state));
            return;
        }
        ObjectNode run = JsonNodeFactory.instance.objectNode().put("name", node.path("name").asText(""))
                .put("status", lower(node.path("status").asText("")));
        if (node.path("conclusion").isTextual()) {
            run.put("conclusion", lower(node.path("conclusion").asText()));
        }
        runs.add(run);
    }

    private static String lower(String value) {
        return value.toLowerCase(Locale.ROOT);
    }
}
