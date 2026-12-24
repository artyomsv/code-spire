package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestLander.Block;
import dev.codespire.contract.port.PullRequestLander.BlockItem;
import dev.codespire.contract.port.PullRequestLander.BlockRule;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.MergeBlocks;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Why GitHub blocks a merge, rule by rule; a rule that cannot be read is said to be unread, never met. */
class GitHubMergeBlocksTest {

    private static final String REPO = "/repos/TEST-owner/TEST-repo";
    private static final String HEAD = "b".repeat(40);
    private static final String AT_HEAD = "\"headRefOid\":\"" + HEAD + "\",";
    private static final String NO_REVIEW = "{" + AT_HEAD + "\"reviewDecision\":null,\"latestOpinionatedReviews\":{\"nodes\":[]}}";
    private final RepoRef repo = new RepoRef("TEST-owner", "TEST-repo");
    private ReviewChecks required = checks(Checks.PASSED, List.of(), List.of());
    private WireMockServer api;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        rules("[]");
        branch(false);
        graphQl("latestOpinionatedReviews", NO_REVIEW);
        threads("");
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private static ReviewChecks checks(Checks state, List<String> failed, List<String> missing) {
        return new ReviewChecks(blockedAt(HEAD, state, failed), CheckScope.REQUIRED, missing);
    }

    private static LandState blockedAt(String head, Checks state, List<String> failed) {
        CheckSummary summary = new CheckSummary(state, 1, 1, failed.stream()
                .map(name -> new FailedCheck(name, "failure", "", "", List.of())).toList());
        return new LandState("open", false, null, null, head, "TEST-head", "main", "a".repeat(40), true, "blocked", summary);
    }

    private void rules(String json) {
        api.stubFor(get(urlPathEqualTo(REPO + "/rules/branches/main")).willReturn(okJson(json)));
    }

    private void pullRequestRule(int approvals, boolean owners, boolean threads) {
        rules("[{\"type\":\"pull_request\",\"parameters\":{\"required_approving_review_count\":" + approvals
                + ",\"require_code_owner_review\":" + owners + ",\"required_review_thread_resolution\":" + threads + "}}]");
    }

    private void branch(boolean protectedBranch) {
        api.stubFor(get(urlPathEqualTo(REPO + "/branches/main")).willReturn(okJson("{\"protected\":" + protectedBranch
                + ",\"protection\":{\"enabled\":" + protectedBranch + "}}")));
    }

    private void graphQl(String asks, String pullRequest) {
        api.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing(asks))
                .willReturn(okJson("{\"data\":{\"repository\":{\"pullRequest\":" + pullRequest + "}}}")));
    }

    private void threads(String nodes) {
        graphQl("reviewThreads", "{\"reviewThreads\":{\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":null},\"nodes\":[" + nodes + "]}}");
    }

    private static String openThread(long id) {
        return "{\"isResolved\":false,\"path\":\"docs/TEST.md\",\"line\":" + id + ",\"opened\":{\"nodes\":[{\"databaseId\":" + id
                + ",\"url\":\"https://forge.example.test/TEST#" + id + "\",\"author\":{\"databaseId\":900777}}]},\"recent\":{\"nodes\":[]}}";
    }

    private void reviews(String decision, String nodes) {
        reviewPage("{\"hasNextPage\":false}", decision, nodes);
    }

    private void reviewPage(String pageInfo, String decision, String nodes) {
        graphQl("latestOpinionatedReviews", "{" + AT_HEAD + "\"reviewDecision\":\"" + decision
                + "\",\"latestOpinionatedReviews\":{\"pageInfo\":" + pageInfo + ",\"nodes\":[" + nodes + "]}}");
    }

    private static String review(String state, String login) {
        return "{\"state\":\"" + state + "\",\"author\":{\"login\":\"" + login + "\"}}";
    }

    private MergeBlocks read() {
        GitHubClient client = new GitHubClient(new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper());
        return new GitHubMergeBlocks(client, new GitHubMergeBlocks.Target(repo, 42, "main", HEAD), () -> required).read();
    }

    private Block only(MergeBlocks blocks) {
        assertEquals(1, blocks.found().size(), blocks.toString());
        return blocks.found().getFirst();
    }

    @Test
    void openThreadsAreNamedWithTheirLinksWhenTheBranchRequiresThemResolved() {
        pullRequestRule(0, false, true);
        threads(openThread(7) + "," + openThread(8));

        MergeBlocks blocks = read();

        assertEquals(new Block(BlockRule.UNRESOLVED_THREADS, true, 2, null, List.of(
                new BlockItem("docs/TEST.md:7", "https://forge.example.test/TEST#7"),
                new BlockItem("docs/TEST.md:8", "https://forge.example.test/TEST#8"))), only(blocks));
        assertEquals(List.of(), blocks.unread());
    }

    @Test
    void openThreadsNobodyRequiresAreNotTheCause() {
        pullRequestRule(0, false, false);
        threads(openThread(7));

        assertEquals(new MergeBlocks(List.of(), List.of()), read(), "read in full, and nothing explains it");
        api.verify(0, postRequestedFor(urlPathEqualTo("/graphql")).withRequestBody(containing("reviewThreads")));
    }

    @Test
    void openThreadsAreOnlyPossibleWhenTheRulesCouldNotBeRead() {
        api.stubFor(get(urlPathEqualTo(REPO + "/rules/branches/main")).willReturn(status(403)));
        threads(openThread(7));

        MergeBlocks blocks = read();

        assertFalse(only(blocks).required(), "GitHub did not say that the branch requires it");
        assertEquals(List.of(BlockRule.BRANCH_RULES), blocks.unread());
    }

    @Test
    void classicProtectionThatRequiresResolvedThreadsIsRead() {
        branch(true);
        graphQl("branchProtectionRule", "{\"baseRef\":{\"branchProtectionRule\":{\"requiresConversationResolution\":true,"
                + "\"requiresApprovingReviews\":false,\"requiredApprovingReviewCount\":null,\"requiresCodeOwnerReviews\":false}}}");
        threads(openThread(7));

        assertTrue(only(read()).required());
    }

    @Test
    void aProtectionThisTokenMayNotSeeIsNeverReadAsNone() {
        branch(true);
        graphQl("branchProtectionRule", "{\"baseRef\":{\"branchProtectionRule\":null}}");
        threads(openThread(7));

        MergeBlocks blocks = read();

        assertEquals(BlockRule.UNRESOLVED_THREADS, only(blocks).rule());
        assertFalse(only(blocks).required());
        assertEquals(List.of(BlockRule.BRANCH_RULES), blocks.unread(), "the rule is there and was not seen");
    }

    /** What GitHub answers for a branch that only a ruleset protects: protected, with classic protection off. */
    @Test
    void aBranchThatOnlyARulesetProtectsHasNoClassicRuleToRead() {
        pullRequestRule(0, false, false);
        api.stubFor(get(urlPathEqualTo(REPO + "/branches/main")).willReturn(okJson("{\"protected\":true,\"protection\":{\"enabled\":false}}")));

        assertEquals(new MergeBlocks(List.of(), List.of()), read());
    }

    @Test
    void aMissingApprovalIsCounted() {
        pullRequestRule(2, false, false);
        reviews("REVIEW_REQUIRED", review("APPROVED", "TEST-one") + "," + review("COMMENTED", "TEST-two"));

        assertEquals(new Block(BlockRule.MISSING_APPROVAL, true, 1, 2, List.of()), only(read()));
    }

    @Test
    void anApprovalIsNotCountedFromAPartOfTheReviews() {
        pullRequestRule(2, false, false);
        reviewPage("{\"hasNextPage\":true}", "REVIEW_REQUIRED", review("APPROVED", "TEST-one"));

        assertEquals(new Block(BlockRule.MISSING_APPROVAL, true, null, null, List.of()), only(read()));
    }

    /** A pending request does not prove it: GitHub keeps the request to a second owner open after the first approved. */
    @Test
    void aCodeOwnerIsAPossibleCauseAndTheReviewStaysTheKnownOne() {
        pullRequestRule(1, true, false);
        reviews("REVIEW_REQUIRED", review("APPROVED", "TEST-one"));
        graphQl("asCodeOwner", "{\"reviewRequests\":{\"nodes\":[{\"asCodeOwner\":true,\"requestedReviewer\":{\"slug\":\"TEST-owners\"}},"
                + "{\"asCodeOwner\":false,\"requestedReviewer\":{\"login\":\"TEST-other\"}}]}}");

        assertEquals(List.of(new Block(BlockRule.CODE_OWNER, false, null, null, List.of(new BlockItem("TEST-owners", null))),
                new Block(BlockRule.MISSING_APPROVAL, true, null, null, List.of())), read().found());
    }

    /** The owner approved before the last push, and somebody else must approve it: no owner's request is pending. */
    @Test
    void aReviewThatIsStillAskedForIsNotBlamedOnAnOwner() {
        pullRequestRule(1, true, false);
        reviews("REVIEW_REQUIRED", review("APPROVED", "TEST-owner"));
        graphQl("asCodeOwner", "{\"reviewRequests\":{\"nodes\":[]}}");

        assertEquals(List.of(new Block(BlockRule.CODE_OWNER, false, null, null, List.of()),
                new Block(BlockRule.MISSING_APPROVAL, true, null, null, List.of())), read().found());
    }

    @Test
    void ownersThatCannotBeReadAreUnread() {
        pullRequestRule(1, true, false);
        reviews("REVIEW_REQUIRED", review("APPROVED", "TEST-one"));

        assertEquals(List.of(BlockRule.CODE_OWNER), read().unread(), "who the owner is stays unread");
    }

    @Test
    void aReviewDecisionOfAnotherHeadExplainsNothing() {
        graphQl("latestOpinionatedReviews", "{\"headRefOid\":\"" + "c".repeat(40)
                + "\",\"reviewDecision\":\"REVIEW_REQUIRED\",\"latestOpinionatedReviews\":{\"nodes\":[]}}");

        MergeBlocks blocks = read();

        assertEquals(List.of(), blocks.found());
        assertEquals(List.of(BlockRule.MISSING_APPROVAL, BlockRule.CHANGES_REQUESTED), blocks.unread(), "no rule asks for an owner here");
    }

    @Test
    void checksOfAnotherHeadExplainNothing() {
        required = new ReviewChecks(blockedAt("c".repeat(40), Checks.FAILED, List.of("TEST-build")), CheckScope.REQUIRED, List.of());

        assertEquals(new MergeBlocks(List.of(), List.of(BlockRule.REQUIRED_CHECK)), read());
    }

    @Test
    void whoAskedForChangesIsNamed() {
        reviews("CHANGES_REQUESTED", review("CHANGES_REQUESTED", "TEST-one") + "," + review("APPROVED", "TEST-two"));

        assertEquals(new Block(BlockRule.CHANGES_REQUESTED, true, null, null, List.of(new BlockItem("TEST-one", null))), only(read()));
    }

    @Test
    void requiredChecksThatFailedOrNeverReportedAreNamed() {
        required = checks(Checks.FAILED, List.of("TEST-build"), List.of("TEST-scan"));

        assertEquals(new Block(BlockRule.REQUIRED_CHECK, true, null, null,
                List.of(new BlockItem("TEST-scan", null), new BlockItem("TEST-build", null))), only(read()));
    }

    @Test
    void anotherRuleOfTheBranchIsPossibleAndNeverCalledTheCause() {
        rules("[{\"type\":\"required_signatures\"},{\"type\":\"deletion\"}]");

        assertEquals(new Block(BlockRule.BRANCH_RULES, false, null, null, List.of(new BlockItem("required signatures", null))), only(read()));
    }

    @Test
    void whenNothingCanBeReadEveryRuleIsUnread() {
        api.resetAll();
        GitHubClient client = new GitHubClient(new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper());

        MergeBlocks blocks = new GitHubMergeBlocks(client, new GitHubMergeBlocks.Target(repo, 42, "main", HEAD), () -> {
            throw new IllegalStateException("TEST-unreadable");
        }).read();

        assertEquals(List.of(), blocks.found());
        assertEquals(List.of(BlockRule.BRANCH_RULES, BlockRule.UNRESOLVED_THREADS, BlockRule.MISSING_APPROVAL, BlockRule.CHANGES_REQUESTED,
                BlockRule.CODE_OWNER, BlockRule.REQUIRED_CHECK), blocks.unread());
    }
}
