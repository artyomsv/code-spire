package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.PullRequestLander.Block;
import dev.codespire.contract.port.PullRequestLander.BlockItem;
import dev.codespire.contract.port.PullRequestLander.BlockRule;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.MergeBlocks;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.RepoRef;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Names the rule behind {@code mergeable_state: blocked} (artyomsv/code-spire#655): GitHub's pull request read says only
 * that something blocks. What the target branch requires comes from its rules ({@code rules/branches/{branch}}) and its
 * classic protection; what the pull request lacks comes from its threads, its review decision and its required checks.
 *
 * <p>Every question is asked on its own. One that GitHub refuses or answers in part is {@link MergeBlocks#unread}, and a
 * requirement nobody could read makes a finding possible ({@code required} false), never absent.
 */
final class GitHubMergeBlocks {

    private static final System.Logger LOG = System.getLogger(GitHubMergeBlocks.class.getName());
    private static final int RULE_PAGES = 10;
    private static final int PAGE_SIZE = 100;
    /** Rules this class reads itself, and rules that say nothing about merging a pull request. */
    private static final Set<String> EXPLAINED = Set.of("pull_request", "required_status_checks", "creation", "deletion",
            "non_fast_forward", "copilot_code_review");

    private static final String DECISION = """
            query($owner:String!,$name:String!,$pr:Int!){repository(owner:$owner,name:$name){pullRequest(number:$pr){
              headRefOid reviewDecision latestOpinionatedReviews(first:100,writersOnly:true){
                pageInfo{hasNextPage} nodes{state author{login}}}}}}""";
    private static final String OWNERS = """
            query($owner:String!,$name:String!,$pr:Int!){repository(owner:$owner,name:$name){pullRequest(number:$pr){
              reviewRequests(first:100){nodes{asCodeOwner requestedReviewer{... on User{login} ... on Team{slug}}}}}}}""";
    private static final String PROTECTION = """
            query($owner:String!,$name:String!,$pr:Int!){repository(owner:$owner,name:$name){pullRequest(number:$pr){
              baseRef{branchProtectionRule{requiresConversationResolution requiresApprovingReviews
                requiredApprovingReviewCount requiresCodeOwnerReviews}}}}}""";

    /** The pull request as the forge reported it blocked: an answer about another head or branch does not explain that. */
    record Target(RepoRef repo, long pullRequest, String branch, String head) {
    }

    /** What the target branch asks for; null where GitHub did not say. */
    private record Requirements(Boolean threads, Boolean owners, Integer approvals) {
        static final Requirements NONE = new Requirements(false, false, 0);
        static final Requirements UNKNOWN = new Requirements(null, null, null);

        Requirements and(Requirements other) {
            return new Requirements(either(threads, other.threads), either(owners, other.owners), most(approvals, other.approvals));
        }

        /** One source that requires it is enough; that nobody does takes both. */
        private static Boolean either(Boolean one, Boolean two) {
            if (Boolean.TRUE.equals(one) || Boolean.TRUE.equals(two)) return true;
            return one == null || two == null ? null : false;
        }

        private static Integer most(Integer one, Integer two) {
            int known = Math.max(one == null ? 0 : one, two == null ? 0 : two);
            return known > 0 || one != null && two != null ? Integer.valueOf(known) : null;
        }
    }

    private final GitHubClient client;
    private final Target target;
    private final Supplier<ReviewChecks> requiredChecks;
    private final List<Block> found = new ArrayList<>();
    private final Set<BlockRule> unread = new LinkedHashSet<>();

    GitHubMergeBlocks(GitHubClient client, Target target, Supplier<ReviewChecks> requiredChecks) {
        this.client = client;
        this.target = target;
        this.requiredChecks = requiredChecks;
    }

    MergeBlocks read() {
        Requirements rules = ask(BlockRule.BRANCH_RULES, this::fromRules, Requirements.UNKNOWN);
        Requirements required = rules.and(ask(BlockRule.BRANCH_RULES, this::fromProtection, Requirements.UNKNOWN));
        threads(required.threads());
        reviews(required);
        checks();
        return new MergeBlocks(found, List.copyOf(unread));
    }

    /** The answer, or {@code otherwise} with the question noted as unread. Only the exception's type is logged. */
    private <T> T ask(BlockRule question, Supplier<T> read, T otherwise) {
        try {
            return read.get();
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Why " + target.repo().full() + "#" + target.pullRequest()
                    + " is blocked: " + question + " could not be read (" + failure.getClass().getSimpleName() + ")");
            unread.add(question);
            return otherwise;
        }
    }

    private Requirements fromRules() {
        Requirements required = Requirements.NONE;
        Set<String> others = new LinkedHashSet<>();
        for (JsonNode rule : rules()) {
            String type = rule.path("type").asText("");
            if (type.isBlank()) throw new IllegalStateException("A rule of the target branch named no type");
            if ("pull_request".equals(type)) {
                JsonNode asks = rule.path("parameters");
                required = required.and(new Requirements(flag(asks, "required_review_thread_resolution"),
                        flag(asks, "require_code_owner_review"), count(asks, "required_approving_review_count")));
            } else if (!EXPLAINED.contains(type)) {
                others.add(type);
            }
        }
        if (!others.isEmpty()) {
            found.add(new Block(BlockRule.BRANCH_RULES, false, null, null,
                    others.stream().map(type -> new BlockItem(type.replace('_', ' '), null)).toList()));
        }
        return required;
    }

    private List<JsonNode> rules() {
        List<JsonNode> all = new ArrayList<>();
        for (int page = 1; page <= RULE_PAGES; page++) {
            JsonNode rules = client.getIdentityJson(GitHubHeadChecks.repoPath(target.repo()) + "/rules/branches/" + branch()
                    + "?per_page=" + PAGE_SIZE + "&page=" + page);
            if (!rules.isArray()) throw new IllegalStateException("The rules of the target branch were not a list");
            rules.forEach(all::add);
            if (rules.size() < PAGE_SIZE) return all;
        }
        throw new IllegalStateException("The target branch has more rules than " + RULE_PAGES + " pages");
    }

    /**
     * Classic protection. A branch that is not protected asks for nothing, and neither does one whose classic protection
     * is off: GitHub calls a branch that only a ruleset protects protected too. A rule this token may not see is unread.
     */
    private Requirements fromProtection() {
        JsonNode branch = client.getIdentityJson(GitHubHeadChecks.repoPath(target.repo()) + "/branches/" + branch());
        if (!branch.path("protected").isBoolean()) throw new IllegalStateException("The branch read carried no protected flag");
        if (!branch.path("protected").asBoolean() || Boolean.FALSE.equals(flag(branch.path("protection"), "enabled"))) return Requirements.NONE;
        JsonNode rule = pull(PROTECTION).path("baseRef").path("branchProtectionRule");
        if (!rule.isObject()) throw new IllegalStateException("GitHub named no protection rule of a protected branch");
        Boolean reviews = flag(rule, "requiresApprovingReviews");
        Integer approvals = Boolean.FALSE.equals(reviews) ? Integer.valueOf(0) : count(rule, "requiredApprovingReviewCount");
        return new Requirements(flag(rule, "requiresConversationResolution"), flag(rule, "requiresCodeOwnerReviews"), approvals);
    }

    private void threads(Boolean required) {
        if (Boolean.FALSE.equals(required)) return;
        List<OpenReviewThread> open = ask(BlockRule.UNRESOLVED_THREADS,
                () -> new GitHubReviewThreads(client, target.repo(), target.pullRequest()).read().open(), List.of());
        if (open.isEmpty()) return;
        found.add(new Block(BlockRule.UNRESOLVED_THREADS, Boolean.TRUE.equals(required), open.size(), null,
                open.stream().map(thread -> new BlockItem(place(thread), thread.url())).toList()));
    }

    private static String place(OpenReviewThread thread) {
        if (thread.path() == null || thread.path().isBlank()) return "a conversation";
        return thread.line() == null ? thread.path() : thread.path() + ":" + thread.line();
    }

    /** GitHub's own review decision; it is null when no review is asked for. */
    private void reviews(Requirements required) {
        JsonNode pull = ask(BlockRule.MISSING_APPROVAL, this::decided, null);
        if (pull == null) {
            // The one read that failed is all that says whether changes were asked for, or an owner's review.
            unread.add(BlockRule.CHANGES_REQUESTED);
            if (!Boolean.FALSE.equals(required.owners())) unread.add(BlockRule.CODE_OWNER);
            return;
        }
        String decision = pull.path("reviewDecision").asText("");
        if ("CHANGES_REQUESTED".equals(decision)) {
            found.add(new Block(BlockRule.CHANGES_REQUESTED, true, null, null, reviewers(pull, "CHANGES_REQUESTED")));
        } else if ("REVIEW_REQUIRED".equals(decision)) {
            approvalMissing(required, pull);
        }
    }

    private JsonNode decided() {
        JsonNode pull = pull(DECISION);
        if (pull.path("reviewDecision").isMissingNode() || !pull.path("latestOpinionatedReviews").path("nodes").isArray()) {
            throw new IllegalStateException("GitHub answered no review decision");
        }
        if (!target.head().equals(pull.path("headRefOid").asText(""))) {
            throw new IllegalStateException("The pull request has another head than the one that was blocked");
        }
        return pull;
    }

    private static List<BlockItem> reviewers(JsonNode pull, String state) {
        List<BlockItem> names = new ArrayList<>();
        for (JsonNode review : pull.path("latestOpinionatedReviews").path("nodes")) {
            if (state.equals(review.path("state").asText())) {
                names.add(new BlockItem(review.path("author").path("login").asText("a deleted account"), null));
            }
        }
        return names;
    }

    /**
     * GitHub says that a review is missing, and not which one. The numbers are given only when they explain it: the
     * approvals were all read and are too few. An owner is a possible cause and never a known one: GitHub keeps the
     * request to a second owner open after the first one approved, and an approval that counts for the number may be too
     * old to count for the owner.
     */
    private void approvalMissing(Requirements required, JsonNode pull) {
        int have = reviewers(pull, "APPROVED").size();
        Integer need = required.approvals();
        boolean isWhole = Boolean.FALSE.equals(flag(pull.path("latestOpinionatedReviews").path("pageInfo"), "hasNextPage"));
        boolean isShort = isWhole && need != null && have < need;
        List<BlockItem> owners = Boolean.FALSE.equals(required.owners()) ? List.of()
                : ask(BlockRule.CODE_OWNER, this::pendingOwners, List.of());
        if (!owners.isEmpty() || Boolean.TRUE.equals(required.owners())) {
            found.add(new Block(BlockRule.CODE_OWNER, false, null, null, owners));
        }
        found.add(new Block(BlockRule.MISSING_APPROVAL, true, isShort ? Integer.valueOf(have) : null, isShort ? need : null, List.of()));
    }

    /** The code owners whose review GitHub still waits for. */
    private List<BlockItem> pendingOwners() {
        JsonNode requests = pull(OWNERS).path("reviewRequests").path("nodes");
        if (!requests.isArray()) throw new IllegalStateException("GitHub listed no review requests");
        List<BlockItem> owners = new ArrayList<>();
        for (JsonNode request : requests) {
            if (!request.path("asCodeOwner").asBoolean(false)) continue;
            JsonNode reviewer = request.path("requestedReviewer");
            owners.add(new BlockItem(reviewer.path("login").asText(reviewer.path("slug").asText("a code owner")), null));
        }
        return owners;
    }

    /** The required checks that failed or never reported. One still running without a name is not told apart, so unread. */
    private void checks() {
        ReviewChecks checks = ask(BlockRule.REQUIRED_CHECK, this::checksOfBlockedHead, null);
        if (checks == null || checks.counted() != CheckScope.REQUIRED) return;
        Set<String> names = new LinkedHashSet<>(checks.missing());
        checks.pullRequest().checks().failed().stream().map(FailedCheck::name).forEach(names::add);
        if (!names.isEmpty()) {
            found.add(new Block(BlockRule.REQUIRED_CHECK, true, null, null,
                    names.stream().map(name -> new BlockItem(name, null)).toList()));
        } else if (checks.pullRequest().checks().state() != dev.codespire.contract.port.PullRequestLander.Checks.PASSED) {
            unread.add(BlockRule.REQUIRED_CHECK);
        }
    }

    /** The REST fallback of the check read takes whichever head is current, so the answer names whose checks it holds. */
    private ReviewChecks checksOfBlockedHead() {
        ReviewChecks checks = requiredChecks.get();
        if (!target.head().equals(checks.pullRequest().headSha()) || !target.branch().equals(checks.pullRequest().baseBranch())) {
            throw new IllegalStateException("The checks are of another head or base than the one that was blocked");
        }
        return checks;
    }

    private JsonNode pull(String query) {
        JsonNode pull = client.postGraphQl(query, Map.of("owner", target.repo().workspace(), "name", target.repo().slug(),
                "pr", (int) target.pullRequest())).path("repository").path("pullRequest");
        if (!pull.isObject()) throw new IllegalStateException("GitHub answered no pull request");
        return pull;
    }

    private String branch() {
        if (target.branch() == null || target.branch().isBlank()) throw new IllegalStateException("The pull request named no target branch");
        return URLEncoder.encode(target.branch(), StandardCharsets.UTF_8);
    }

    /** Null when the field is not a boolean: an answer without it says nothing. */
    private static Boolean flag(JsonNode from, String field) {
        return from.path(field).isBoolean() ? Boolean.valueOf(from.path(field).asBoolean()) : null;
    }

    private static Integer count(JsonNode from, String field) {
        return from.path(field).isIntegralNumber() ? Integer.valueOf(from.path(field).asInt()) : null;
    }
}
