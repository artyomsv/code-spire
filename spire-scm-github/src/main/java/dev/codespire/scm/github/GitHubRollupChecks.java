package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The pull request with the checks a review waits for, from the head's status rollup and the target branch's required
 * checks ({@link GitHubRequiredContexts}), in the repository's {@link CheckScope}:
 *
 * <ul>
 *   <li>{@code REQUIRED}: the checks GitHub marks required for the pull request ({@code isRequired}) and every check
 *   that meets a requirement of the branch; every check when nothing is required (counted {@code ALL}).</li>
 *   <li>{@code ALL}: every check the rollup reports.</li>
 * </ul>
 *
 * <p>In both, a requirement no reported check meets is counted pending and named in {@link ReviewChecks#missing}: it
 * is not in the rollup until it reports (artyomsv/code-spire#627). A check meets a requirement by its name, and by its
 * app when the requirement pins one; GitHub's own {@code isRequired} on a check of that name meets it too. A report from
 * another head is never in this head's rollup.
 *
 * <p>The state, the target branch and the checks come from one query, so a verdict never joins the checks one branch
 * requires with a pull request moved to another. The rollup lists the runs the REST read does, a cancelled run beside
 * the newer one that replaced it included ({@link SupersededCancellations}). Anything missing from an answer fails the
 * read: a gap read as "nothing there" could start a review on red checks (review of PR artyomsv/code-spire#544).
 */
final class GitHubRollupChecks {

    static final int PAGES = 10;
    private static final CheckSummary NONE_COUNTED = new CheckSummary(Checks.PASSED, 0, 0, List.of());
    private static final String EXPECTED = "EXPECTED";
    private static final String COMPLETED = "COMPLETED";
    private static final String CANCELLED = "CANCELLED";
    private static final String QUERY = """
            query($owner: String!, $name: String!, $oid: GitObjectID!, $number: Int!, $after: String) {
              repository(owner: $owner, name: $name) {
                pullRequest(number: $number) { state merged headRefOid headRefName baseRefName baseRefOid }
                object(oid: $oid) {
                  ... on Commit {
                    statusCheckRollup {
                      contexts(first: 100, after: $after) {
                        totalCount
                        pageInfo { hasNextPage endCursor }
                        nodes {
                          __typename
                          ... on CheckRun {
                            id databaseId name status conclusion isRequired(pullRequestNumber: $number)
                            checkSuite { databaseId app { databaseId slug } }
                          }
                          ... on StatusContext { id context state isRequired(pullRequestNumber: $number) }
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
    private final CheckScope scope;
    private final List<JsonNode> nodes = new ArrayList<>();
    private final Set<String> ids = new HashSet<>();

    private GitHubRollupChecks(GitHubClient client, Target target, CheckScope scope) {
        this.client = client;
        this.target = target;
        this.scope = scope;
    }

    static ReviewChecks read(GitHubClient client, Target target, CheckScope scope) {
        return new GitHubRollupChecks(client, target, scope).read();
    }

    private ReviewChecks read() {
        JsonNode pull = null;
        String after = null;
        for (int page = 1; page <= PAGES; page++) {
            JsonNode repository = client.postGraphQl(QUERY, variables(after)).path("repository");
            String base = pull == null ? null : text(pull, "baseRefName");
            pull = repository.path("pullRequest");
            if (base != null && !base.equals(text(pull, "baseRefName"))) {
                throw new IllegalStateException("The pull request's target branch changed while its checks were read");
            }
            JsonNode rollup = repository.path("object").path("statusCheckRollup");
            if (page == 1 && rollup.isNull()) return counted(pull); // GitHub's answer for no checks reported at all
            JsonNode contexts = rollup.path("contexts");
            keepPage(contexts);
            if (!contexts.path("pageInfo").path("hasNextPage").asBoolean()) {
                requireAll(contexts);
                return counted(pull);
            }
            after = nextCursor(contexts, after);
        }
        // What was read decides nothing, so the requirements are not asked.
        return new ReviewChecks(landState(pull, GitHubCheckReduction.incomplete(NONE_COUNTED)), scope, List.of());
    }

    /** The whole rollup read: the target branch's requirements are read now, for the branch this answer named. */
    private ReviewChecks counted(JsonNode pull) {
        LandState state = landState(pull, null);
        List<GitHubRequiredContexts.Required> requirements =
                GitHubRequiredContexts.of(client, target.repo(), state.baseBranch());
        List<String> missing = missing(requirements);
        boolean anyRequired = !requirements.isEmpty() || nodes.stream().anyMatch(GitHubRollupChecks::required);
        CheckScope set = scope == CheckScope.REQUIRED && anyRequired ? CheckScope.REQUIRED : CheckScope.ALL;
        List<JsonNode> kept = set == CheckScope.ALL ? nodes
                : nodes.stream().filter(node -> required(node) || requirements.stream().anyMatch(r -> meets(node, r)))
                .toList();
        return new ReviewChecks(landState(pull, reduced(kept, missing)), set, missing);
    }

    /** The required contexts no reported check meets, each name once. */
    private List<String> missing(List<GitHubRequiredContexts.Required> requirements) {
        Set<String> missing = new LinkedHashSet<>();
        for (GitHubRequiredContexts.Required requirement : requirements) {
            if (nodes.stream().noneMatch(node -> meets(node, requirement))) missing.add(requirement.context());
        }
        return List.copyOf(missing);
    }

    /**
     * A reported check meets a requirement with its name, from the pinned app when there is one. GitHub's own
     * {@code isRequired} on that name meets it too: GitHub knows rules this read may not (a required workflow).
     */
    private static boolean meets(JsonNode node, GitHubRequiredContexts.Required requirement) {
        if (!requirement.context().equals(nameOf(node))) return false;
        return required(node) || requirement.appId() == null || requirement.appId().equals(appOf(node));
    }

    private static String nameOf(JsonNode node) {
        return "StatusContext".equals(text(node, "__typename")) ? text(node, "context") : text(node, "name");
    }

    /** A check run's app; a commit status names none, so it meets only a requirement with no app or GitHub's flag. */
    private static Long appOf(JsonNode node) {
        JsonNode app = node.path("checkSuite").path("app").path("databaseId");
        return app.isIntegralNumber() ? app.asLong() : null;
    }

    /** GitHub's own total says whether every check was read: one lost on any page could be the red one. */
    private void requireAll(JsonNode contexts) {
        if (!contexts.path("totalCount").isInt()) throw unreadable("totalCount");
        if (contexts.path("totalCount").asInt() != nodes.size()) {
            throw new IllegalStateException("GitHub's status rollup names " + contexts.path("totalCount").asInt()
                    + " checks and sent " + nodes.size());
        }
    }

    /** Where the next page starts; a cursor that does not move would ask for the same page again. */
    private static String nextCursor(JsonNode contexts, String after) {
        String next = text(contexts.path("pageInfo"), "endCursor");
        if (next.isBlank() || next.equals(after)) throw unreadable("endCursor");
        return next;
    }

    /** Keeps one page's checks. GitHub's pages are offsets, so a check that arrives in between can repeat another. */
    private void keepPage(JsonNode contexts) {
        if (!contexts.path("nodes").isArray()) throw unreadable("nodes");
        for (JsonNode node : contexts.path("nodes")) {
            if (!node.path("isRequired").isBoolean()) throw unreadable("isRequired");
            if (!ids.add(text(node, "id"))) throw new IllegalStateException("GitHub's status rollup sent one check twice");
            nodes.add(node);
        }
        if (!contexts.path("pageInfo").path("hasNextPage").isBoolean()) throw unreadable("hasNextPage");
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

    /** The kept checks, and each missing requirement as a pending status, reduced like the REST read's. */
    private CheckSummary reduced(List<JsonNode> kept, List<String> missing) {
        ArrayNode statuses = JsonNodeFactory.instance.arrayNode();
        List<JsonNode> runs = new ArrayList<>();
        for (JsonNode node : kept) {
            if ("StatusContext".equals(text(node, "__typename"))) statuses.add(status(node));
            else runs.add(run(node));
        }
        missing.forEach(context -> statuses.add(JsonNodeFactory.instance.objectNode().put("context", context)
                .put("state", "pending")));
        // Asked of every check, not only the required ones: the required one may be the sum of cancelled optional jobs.
        Map<Long, SupersededCancellations.WorkflowRun> workflows = nodes.stream().anyMatch(GitHubRollupChecks::cancelled)
                ? GitHubHeadChecks.workflowsOf(client, target.repo(), target.head()) : Map.of();
        return GitHubCheckReduction.reduce(statuses, SupersededCancellations.drop(runs, workflows));
    }

    private static boolean cancelled(JsonNode node) {
        return CANCELLED.equals(node.path("conclusion").asText(""));
    }

    private static boolean required(JsonNode node) {
        return node.path("isRequired").asBoolean();
    }

    /** The land fields the query does not ask for are null: only the review wait reads this state. */
    private static LandState landState(JsonNode pull, CheckSummary checks) {
        if (!pull.path("merged").isBoolean()) throw unreadable("merged");
        return new LandState(lower(pull, "state"), pull.path("merged").asBoolean(), null, null, text(pull, "headRefOid"),
                text(pull, "headRefName"), text(pull, "baseRefName"), text(pull, "baseRefOid"), null, null, checks);
    }

    /** A status in the REST shape the reduction reads; one GitHub still expects is pending. */
    private static ObjectNode status(JsonNode node) {
        String state = text(node, "state");
        return JsonNodeFactory.instance.objectNode().put("context", text(node, "context"))
                .put("state", EXPECTED.equals(state) ? "pending" : lower(node, "state"));
    }

    /** A run in the REST shape the reduction reads; an id GitHub left out stays 0, which replaces nothing. */
    private static ObjectNode run(JsonNode node) {
        ObjectNode run = JsonNodeFactory.instance.objectNode().put("id", node.path("databaseId").asLong())
                .put("name", text(node, "name")).put("status", lower(node, "status"));
        if (COMPLETED.equals(text(node, "status"))) run.put("conclusion", lower(node, "conclusion"));
        JsonNode suite = node.path("checkSuite");
        run.putObject("check_suite").put("id", suite.path("databaseId").asLong());
        run.putObject("app").put("id", suite.path("app").path("databaseId").asLong())
                .put("slug", suite.path("app").path("slug").asText(""));
        return run;
    }

    private static String lower(JsonNode node, String field) {
        return text(node, field).toLowerCase(Locale.ROOT);
    }

    private static String text(JsonNode node, String field) {
        if (!node.path(field).isTextual()) throw unreadable(field);
        return node.path(field).asText();
    }

    private static IllegalStateException unreadable(String field) {
        return new IllegalStateException("GitHub's status rollup answer carried no usable " + field);
    }
}
