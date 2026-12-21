package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.contract.port.PullRequestLander.ReviewRead;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.scm.github.GitHubRequiredContexts.Required;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * What the requirement read refuses to guess (review of PR artyomsv/code-spire#630): a pin met by another app, two pins
 * on one name, a required workflow, a rule with no type and a pin that is not a number.
 */
class GitHubRequiredChecksStrictTest {

    private final RepoRef repo = new RepoRef("TEST-owner", "TEST-repo");
    private WireMockServer api;
    private GitHubPullRequestLander lander;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        lander = new GitHubPullRequestLander(new GitHubClient(
                new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper()));
        RequirementsJson.none(api);
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private void rollup(String... nodes) {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.lastPage("main", nodes))));
    }

    private ReviewChecks read() {
        return lander.readForReview(new ReviewRead(repo, 42, RollupJson.HEAD, CheckScope.REQUIRED));
    }

    /** GitHub's flag says the name is required, not which of two pins on it the run meets: the app decides. */
    @Test
    void aFlaggedRunOfAnotherAppDoesNotMeetAPinnedRequirement() {
        rollup(RollupJson.run("build", "SUCCESS").json()); // flagged, app 15368
        RequirementsJson.rules(api, "main", RequirementsJson.pinned(new Required("build", 15368L)),
                RequirementsJson.pinned(new Required("build", 999L)));
        ReviewChecks read = read();
        assertEquals(new CheckSummary(Checks.PENDING, 1, 2, List.of()), read.pullRequest().checks());
        assertEquals(List.of("build"), read.missing());
    }

    /** Two pins on one name that have not reported are two checks, each named with its app. */
    @Test
    void twoPinsOnOneNameAreCountedAndNamedApart() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.noRollup("main"))));
        RequirementsJson.rules(api, "main", RequirementsJson.pinned(new Required("build", 1L)),
                RequirementsJson.pinned(new Required("build", 2L)));
        ReviewChecks read = read();
        assertEquals(new CheckSummary(Checks.PENDING, 0, 2, List.of()), read.pullRequest().checks());
        assertEquals(List.of("build (app 1)", "build (app 2)"), read.missing());
    }

    /** A flagged commit status names no app: with two pins on its name, nothing says which one it meets. */
    @Test
    void aFlaggedStatusUnderTwoPinsIsUnreadable() {
        rollup(RollupJson.status("build", "SUCCESS"));
        RequirementsJson.rules(api, "main", RequirementsJson.pinned(new Required("build", 1L)),
                RequirementsJson.pinned(new Required("build", 2L)));
        assertThrows(GitHubRequiredContexts.Unreadable.class, this::read);
    }

    /**
     * The flag on a status may come from a requirement on its name from any app: beside a pin on that name, it does not
     * show that the pinned app reported (review of PR artyomsv/code-spire#630).
     */
    @Test
    void aFlaggedStatusUnderAPinAndAnAnyAppRequirementIsUnreadable() {
        rollup(RollupJson.status("build", "SUCCESS"));
        RequirementsJson.rules(api, "main", RequirementsJson.ruleJson("{\"context\":\"build\"}"),
                RequirementsJson.pinned(new Required("build", 1L)));
        assertThrows(GitHubRequiredContexts.Unreadable.class, this::read);
    }

    /** Under one pin, GitHub's flag on the status is what meets it. */
    @Test
    void aFlaggedStatusMeetsItsOnePin() {
        rollup(RollupJson.status("build", "SUCCESS"));
        RequirementsJson.pinnedRule(api, "main", new Required("build", 1L));
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), read().pullRequest().checks());
    }

    /** A name is one line in the wait's notice, however GitHub spelled it. */
    @Test
    void aLineBreakInANameIsASpace() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.noRollup("main"))));
        RequirementsJson.rule(api, "main", "integration\\nwindows");
        assertEquals(List.of("integration windows"), read().missing());
    }

    /** A required workflow's jobs have no name before they report, so nothing can say they all have. */
    @Test
    void aRequiredWorkflowIsUnreadable() {
        rollup(RollupJson.run("lint", "SUCCESS").optional().json());
        RequirementsJson.rules(api, "main", "{\"type\":\"workflows\",\"parameters\":{\"workflows\":[]}}");
        assertThrows(GitHubRequiredContexts.Unreadable.class, this::read);
    }

    @Test
    void aRuleWithNoTypeIsUnreadable() {
        rollup(RollupJson.run("lint", "SUCCESS").optional().json());
        RequirementsJson.rules(api, "main", "{\"parameters\":{\"required_status_checks\":[{\"context\":\"ci\"}]}}");
        assertThrows(GitHubRequiredContexts.Unreadable.class, this::read);
    }

    /** Read as "no pin", a pin GitHub wrote another way would let any app's check of that name meet it. */
    @Test
    void aPinThatIsNotANumberIsUnreadable() {
        rollup(RollupJson.run("build", "SUCCESS").optional().json());
        RequirementsJson.rules(api, "main", RequirementsJson.ruleJson("{\"context\":\"build\",\"integration_id\":\"999\"}"));
        assertThrows(GitHubRequiredContexts.Unreadable.class, this::read);
    }
}
