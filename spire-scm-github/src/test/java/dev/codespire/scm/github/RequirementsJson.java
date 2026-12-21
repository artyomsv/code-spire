package dev.codespire.scm.github;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The target branch's required checks, as {@link GitHubRequiredContexts} reads them for TEST-owner/TEST-repo. */
final class RequirementsJson {

    static final String REPO = "/repos/TEST-owner/TEST-repo";
    static final String RULES = REPO + "/rules/branches/";
    static final String BRANCH = REPO + "/branches/";

    private RequirementsJson() {
    }

    /** Every branch requires nothing: no rule, no protection. A test's own stub of a branch wins. */
    static void none(WireMockServer api) {
        api.stubFor(get(urlPathMatching(RULES + ".*")).atPriority(10).willReturn(okJson("[]")));
        api.stubFor(get(urlPathMatching(BRANCH + ".*")).atPriority(10).willReturn(okJson("{\"protected\":false}")));
    }

    /** One ruleset rule on {@code branch} requiring {@code contexts}, each from any app. */
    static void rule(WireMockServer api, String branch, String... contexts) {
        StringBuilder checks = new StringBuilder();
        for (String context : contexts) {
            if (!checks.isEmpty()) checks.append(',');
            checks.append("{\"context\":\"").append(context).append("\"}");
        }
        rules(api, branch, ruleJson(checks.toString()));
    }

    /** One ruleset rule on {@code branch} requiring one check from the app it pins. */
    static void pinnedRule(WireMockServer api, String branch, GitHubRequiredContexts.Required check) {
        rules(api, branch, pinned(check));
    }

    /** The JSON of one pinned requirement inside a rule's list. */
    static String pinned(GitHubRequiredContexts.Required check) {
        return ruleJson("{\"context\":\"" + check.context() + "\",\"integration_id\":" + check.appId() + "}");
    }

    static void rules(WireMockServer api, String branch, String... rules) {
        api.stubFor(get(urlPathEqualTo(RULES + branch)).willReturn(okJson("[" + String.join(",", rules) + "]")));
    }

    static String ruleJson(String checks) {
        return "{\"type\":\"required_status_checks\",\"ruleset_id\":1,\"parameters\":{\"strict_required_status_checks_policy\""
                + ":false,\"required_status_checks\":[" + checks + "]}}";
    }

    /** Classic protection on {@code branch}: its {@code required_status_checks} object as given. */
    static void protection(WireMockServer api, String branch, String requiredStatusChecks) {
        api.stubFor(get(urlPathEqualTo(BRANCH + branch)).willReturn(okJson("{\"name\":\"" + branch
                + "\",\"protected\":true,\"protection\":{\"enabled\":true,\"required_status_checks\":"
                + requiredStatusChecks + "}}")));
    }

    /** No REST read but the two requirement reads: nothing else can fail the wait. */
    static void onlyRequirementsRead(WireMockServer api) {
        for (LoggedRequest request : api.findAll(getRequestedFor(anyUrl()))) {
            String path = request.getUrl();
            assertTrue(path.startsWith(RULES) || path.startsWith(BRANCH), path);
        }
    }
}
