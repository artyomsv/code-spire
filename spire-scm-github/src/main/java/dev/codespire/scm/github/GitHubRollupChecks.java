package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
 * is not in the rollup until it reports (artyomsv/code-spire#627). A check meets a requirement as
 * {@link GitHubRequirementMatch} says. A report from another head is never in this head's rollup.
 *
 * <p>The state, the target branch and the checks come from one query, so a verdict never joins the checks one branch
 * requires with a pull request moved to another. The rollup lists the runs the REST read does, a cancelled run beside
 * the newer one that replaced it included ({@link SupersededCancellations}). Anything missing from an answer fails the
 * read: a gap read as "nothing there" could start a review on red checks (review of PR artyomsv/code-spire#544).
 */
final class GitHubRollupChecks {

    static final int PAGES = 10;
    static final CheckSummary NONE_COUNTED = new CheckSummary(Checks.PASSED, 0, 0, List.of());
    private static final String EXPECTED = "EXPECTED";
    private static final String COMPLETED = "COMPLETED";
    private static final String CANCELLED = "CANCELLED";
    /** Where the query asks for the head's checks; the pull request is beside it. */
    private static final List<String> HEAD_COMMIT = List.of("repository", "object");
    private static final String QUERY = """
            query($owner: String!, $name: String!, $oid: GitObjectID!, $number: Int!, $after: String) {
              repository(owner: $owner, name: $name) {
                pullRequest(number: $number) {
                  state merged mergeable headRefOid headRefName baseRefName baseRefOid baseRef { target { oid } }
                }
                object(oid: $oid) {
                  ... on Commit {
                    statusCheckRollup {
                      contexts(first: 100, after: $after) {
                        totalCount
                        pageInfo { hasNextPage endCursor }
                        nodes {
                          __typename
                          ... on CheckRun {
                            id databaseId name status conclusion detailsUrl isRequired(pullRequestNumber: $number)
                            checkSuite { databaseId app { databaseId slug } }
                          }
                          ... on StatusContext { id context state description isRequired(pullRequestNumber: $number) }
                        }
                      }
                    }
                  }
                }
              }
            }""";

    /** The pull request whose requirements are asked, and the commit whose checks are read. */
    record Target(RepoRef repo, long pullRequest, String head) {}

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
            JsonNode repository = answer(after).path("repository");
            String base = pull == null ? null : text(pull, "baseRefName");
            pull = repository.path("pullRequest");
            if (base != null && !base.equals(text(pull, "baseRefName"))) {
                throw new IllegalStateException("The pull request's target branch changed while its checks were read");
            }
            if (ended(pull)) return undecided(pull);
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
        return undecided(pull);
    }

    /**
     * The checks of a merged or closed pull request decide nothing, so neither they nor the branch's requirements may
     * fail the read: the branch may be gone, and the review's wait must hear that the pull request ended
     * (artyomsv/code-spire#777).
     */
    private static boolean ended(JsonNode pull) {
        return PullRequestPhase.of(text(pull, "state"), pull.path("merged").asBoolean()).ended();
    }

    /** One page. An error that is only about the head's checks does not hide that the pull request ended. */
    private JsonNode answer(String after) {
        try {
            return client.postGraphQl(QUERY, variables(after));
        } catch (GitHubGraphQlException fault) {
            JsonNode data = fault.dataBeside(HEAD_COMMIT).orElseThrow(() -> fault);
            JsonNode pull = data.path("repository").path("pullRequest");
            if (!pull.path("state").isTextual() || !pull.path("merged").isBoolean() || !ended(pull)) throw fault;
            return data;
        }
    }

    /** The pull request with checks that decide nothing; the requirements are not asked. */
    private ReviewChecks undecided(JsonNode pull) {
        return new ReviewChecks(landState(pull, GitHubCheckReduction.incomplete(NONE_COUNTED)), scope, List.of());
    }

    /** The whole rollup read: the target branch's requirements are read now, for the branch this answer named. */
    private ReviewChecks counted(JsonNode pull) {
        LandState state = landState(pull, null);
        List<GitHubRequiredContexts.Required> requirements =
                GitHubRequiredContexts.of(client, target.repo(), state.baseBranch());
        List<GitHubRequirementMatch.Reported> reported = nodes.stream().map(GitHubRollupChecks::reported).toList();
        List<String> missing = GitHubRequirementMatch.labels(GitHubRequirementMatch.unmet(requirements, reported));
        boolean anyRequired = !requirements.isEmpty() || nodes.stream().anyMatch(GitHubRollupChecks::required);
        CheckScope set = scope == CheckScope.REQUIRED && anyRequired ? CheckScope.REQUIRED : CheckScope.ALL;
        List<JsonNode> kept = set == CheckScope.ALL ? nodes : nodes.stream().filter(node -> required(node)
                || requirements.stream().anyMatch(r -> GitHubRequirementMatch.meets(reported(node), r))).toList();
        return new ReviewChecks(landState(pull, reduced(kept, missing)), set, missing);
    }

    /** A rollup node as {@link GitHubRequirementMatch} reads it. */
    private static GitHubRequirementMatch.Reported reported(JsonNode node) {
        return new GitHubRequirementMatch.Reported(nameOf(node), appOf(node), required(node));
    }

    private static String nameOf(JsonNode node) {
        return "StatusContext".equals(text(node, "__typename")) ? text(node, "context") : text(node, "name");
    }

    /** A check run's app; a commit status names none. */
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
        GitHubRequirementMatch.addPending(statuses, missing);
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

    /**
     * The land fields the query does not ask for are null: only the review wait reads this state. Of the merge state it
     * says one thing: {@code dirty} for a pull request that conflicts with its base. GitHub works that out only after it
     * is asked, so any other answer than its two known ones is "not known yet", never "no conflict".
     */
    private static LandState landState(JsonNode pull, CheckSummary checks) {
        if (!pull.path("merged").isBoolean()) throw unreadable("merged");
        Boolean mergeable = mergeable(pull);
        return new LandState(lower(pull, "state"), pull.path("merged").asBoolean(), null, null, text(pull, "headRefOid"),
                text(pull, "headRefName"), text(pull, "baseRefName"), baseTip(pull, mergeable), mergeable,
                Boolean.FALSE.equals(mergeable) ? GitHubPullRequestLander.DIRTY : null, checks);
    }

    private static Boolean mergeable(JsonNode pull) {
        return switch (pull.path("mergeable").asText("")) {
            case "MERGEABLE" -> Boolean.TRUE;
            case "CONFLICTING" -> Boolean.FALSE;
            default -> null;
        };
    }

    /**
     * The base branch as it is now: {@code baseRefOid} stays where it was when the pull request was last pushed to. Blank
     * for a conflicting pull request whose branch GitHub did not send: the kept commit is not what a repair may merge.
     */
    private static String baseTip(JsonNode pull, Boolean mergeable) {
        String tip = pull.path("baseRef").path("target").path("oid").asText("");
        if (!tip.isBlank()) return tip;
        return Boolean.FALSE.equals(mergeable) ? "" : text(pull, "baseRefOid");
    }

    /** A status in the REST shape the reduction reads; one GitHub still expects is pending. */
    private static ObjectNode status(JsonNode node) {
        String state = text(node, "state");
        return JsonNodeFactory.instance.objectNode().put("context", text(node, "context"))
                .put("description", node.path("description").asText(""))
                .put("state", EXPECTED.equals(state) ? "pending" : lower(node, "state"));
    }

    /** A run in the REST shape the reduction reads; an id GitHub left out stays 0, which replaces nothing. */
    private static ObjectNode run(JsonNode node) {
        ObjectNode run = JsonNodeFactory.instance.objectNode().put("id", node.path("databaseId").asLong())
                .put("name", text(node, "name")).put("status", lower(node, "status"));
        if (COMPLETED.equals(text(node, "status"))) run.put("conclusion", lower(node, "conclusion"));
        run.put("details_url", node.path("detailsUrl").asText("")); // a run without a page has no log to read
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
