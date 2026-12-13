package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The pull request with the head's checks that GitHub itself marks required for it ({@code isRequired} on each check of
 * the commit's status rollup), reduced like the whole summary. GitHub applies its own rulesets, app pins, required
 * workflows and classic protection, so nothing here copies those rules (review of PR artyomsv/code-spire#544).
 *
 * <p>The state, the target branch and the required checks come from one query, so a verdict never joins the checks one
 * branch requires with a pull request moved to another. A target branch that changes between two pages fails the read.
 *
 * <p>Like the REST read, the rollup keeps a cancelled run beside the newer run that replaced it, so
 * {@link SupersededCancellations} applies here too; its workflow read is made only when a required run was cancelled. A
 * required check that has reported nothing is not in the rollup, so it is not waited for (docs/UNVERIFIED.md).
 */
final class GitHubRequiredChecks {

    static final int PAGES = 10;
    private static final String EXPECTED = "EXPECTED";
    private static final String QUERY = """
            query($owner: String!, $name: String!, $oid: GitObjectID!, $number: Int!, $after: String) {
              repository(owner: $owner, name: $name) {
                pullRequest(number: $number) { state merged headRefOid headRefName baseRefName baseRefOid }
                object(oid: $oid) {
                  ... on Commit {
                    statusCheckRollup {
                      contexts(first: 100, after: $after) {
                        pageInfo { hasNextPage endCursor }
                        nodes {
                          __typename
                          ... on CheckRun {
                            databaseId name status conclusion isRequired(pullRequestNumber: $number)
                            checkSuite { databaseId app { databaseId slug } }
                          }
                          ... on StatusContext { context state isRequired(pullRequestNumber: $number) }
                        }
                      }
                    }
                  }
                }
              }
            }""";

    /** The pull request whose requirements are asked, and the commit whose checks are read. */
    record Target(RepoRef repo, long pullRequest, String head) {
    }

    private final GitHubClient client;
    private final Target target;
    private final ArrayNode statuses = JsonNodeFactory.instance.arrayNode();
    private final List<JsonNode> runs = new ArrayList<>();

    private GitHubRequiredChecks(GitHubClient client, Target target) {
        this.client = client;
        this.target = target;
    }

    /** Null when GitHub marks no check of the head required: then every check counts. */
    static LandState read(GitHubClient client, Target target) {
        return new GitHubRequiredChecks(client, target).read();
    }

    private LandState read() {
        String base = null;
        String after = null;
        JsonNode pull = null;
        for (int page = 1; page <= PAGES; page++) {
            JsonNode repository = client.postGraphQl(QUERY, variables(after)).path("repository");
            pull = repository.path("pullRequest");
            String baseNow = pull.path("baseRefName").asText("");
            if (baseNow.isEmpty() || (base != null && !base.equals(baseNow))) {
                throw new IllegalStateException("The pull request's target branch is missing or changed between pages");
            }
            base = baseNow;
            JsonNode contexts = repository.path("object").path("statusCheckRollup").path("contexts");
            if (page == 1 && contexts.isMissingNode()) return null; // the head has no checks at all
            contexts(contexts).forEach(this::keepRequired);
            if (!contexts.path("pageInfo").path("hasNextPage").asBoolean()) {
                return statuses.isEmpty() && runs.isEmpty() ? null : landState(pull, reduced());
            }
            after = contexts.path("pageInfo").path("endCursor").asText();
        }
        return landState(pull, GitHubCheckReduction.incomplete(reduced()));
    }

    /** The page's checks. A page without them, or without a usable page mark, is a fault, never the end of the list. */
    private static JsonNode contexts(JsonNode contexts) {
        JsonNode info = contexts.path("pageInfo");
        boolean usable = contexts.path("nodes").isArray() && info.path("hasNextPage").isBoolean()
                && (!info.path("hasNextPage").asBoolean() || info.path("endCursor").isTextual());
        if (!usable) throw new IllegalStateException("GitHub answered a status rollup page that cannot be read");
        return contexts.path("nodes");
    }

    private Map<String, Object> variables(String after) {
        Map<String, Object> variables = new HashMap<>(); // the first page's cursor is null, which Map.of refuses
        variables.put("owner", target.repo().workspace());
        variables.put("name", target.repo().slug());
        variables.put("oid", target.head());
        variables.put("number", target.pullRequest());
        variables.put("after", after);
        return variables;
    }

    private CheckSummary reduced() {
        Map<Long, Long> workflows = SupersededCancellations.anyCancelled(runs)
                ? GitHubHeadChecks.workflowsOf(client, target.repo(), target.head()) : Map.of();
        return GitHubCheckReduction.reduce(statuses, SupersededCancellations.drop(runs, workflows));
    }

    /** The land fields the query does not ask for are null: only the review wait reads this state. */
    private static LandState landState(JsonNode pull, CheckSummary checks) {
        return new LandState(lower(pull, "state"), pull.path("merged").asBoolean(false), null, null,
                pull.path("headRefOid").asText(""), pull.path("headRefName").asText(""),
                pull.path("baseRefName").asText(""), pull.path("baseRefOid").asText(""), null, null, checks);
    }

    /** A required node in the REST shape the reduction reads: lower-case states, EXPECTED as pending. */
    private void keepRequired(JsonNode node) {
        if (!node.path("isRequired").asBoolean(false)) return;
        if ("StatusContext".equals(node.path("__typename").asText(""))) {
            statuses.addObject().put("context", node.path("context").asText(""))
                    .put("state", EXPECTED.equals(node.path("state").asText("")) ? "pending" : lower(node, "state"));
            return;
        }
        ObjectNode run = JsonNodeFactory.instance.objectNode().put("id", node.path("databaseId").asLong())
                .put("name", node.path("name").asText("")).put("status", lower(node, "status"));
        if (node.path("conclusion").isTextual()) run.put("conclusion", lower(node, "conclusion"));
        JsonNode suite = node.path("checkSuite");
        run.putObject("check_suite").put("id", suite.path("databaseId").asLong());
        run.putObject("app").put("id", suite.path("app").path("databaseId").asLong())
                .put("slug", suite.path("app").path("slug").asText(""));
        runs.add(run);
    }

    private static String lower(JsonNode node, String field) {
        return node.path(field).asText("").toLowerCase(Locale.ROOT);
    }
}
