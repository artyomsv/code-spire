package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.scm.RepoRef;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The status checks a target branch requires, read apart from the head's rollup: a required check that has reported
 * nothing is not in the rollup, so the rollup alone let a green subset start a review
 * (artyomsv/code-spire#627). Two sources, both readable with read access:
 *
 * <ul>
 *   <li>the rules that apply to the branch ({@code GET /repos/{o}/{r}/rules/branches/{branch}}): each
 *   {@code required_status_checks} rule's contexts, with the app it pins ({@code integration_id}) or none;</li>
 *   <li>classic branch protection, as the branch read reports it ({@code protection.required_status_checks}):
 *   {@code checks} with their {@code app_id}, else {@code contexts}; nothing when enforcement is {@code off}.</li>
 * </ul>
 *
 * <p>A {@code workflows} rule requires checks no read can name before they report, so it is unreadable too
 * (review of PR artyomsv/code-spire#630). A read that fails, or an answer missing what it needs, throws
 * {@link Unreadable}: an unreadable lookup never establishes that nothing is required, and its failure is the wait's
 * unreadable path, never the REST fallback.
 */
final class GitHubRequiredContexts {

    static final int PAGES = 10;
    private static final int PAGE_SIZE = 100;
    private static final String RULE = "required_status_checks";
    private static final String WORKFLOWS = "workflows";

    /** One required context, and the app that must report it; {@code appId} null means any source. */
    record Required(String context, Long appId) {
    }

    /** The requirements could not be read in full; the cause carries the forge's own reason when it gave one. */
    static final class Unreadable extends IllegalStateException {
        Unreadable(String message, Throwable cause) {
            super(message, cause);
        }

        Unreadable(String message) {
            super(message);
        }
    }

    private GitHubRequiredContexts() {
    }

    /** Every status check the branch requires, each requirement once, in the order GitHub listed them. */
    static List<Required> of(GitHubClient client, RepoRef repo, String branch) {
        if (branch == null || branch.isBlank()) throw new Unreadable("The pull request carried no target branch");
        String encoded = URLEncoder.encode(branch, StandardCharsets.UTF_8);
        Set<Required> required = new LinkedHashSet<>();
        try {
            rules(client, GitHubHeadChecks.repoPath(repo) + "/rules/branches/" + encoded, required);
            protection(client.getIdentityJson(GitHubHeadChecks.repoPath(repo) + "/branches/" + encoded), required);
        } catch (GitHubApiException failure) {
            throw new Unreadable("The required checks of " + branch + " could not be read", failure);
        }
        return List.copyOf(required);
    }

    private static void rules(GitHubClient client, String path, Set<Required> required) {
        for (int page = 1; page <= PAGES; page++) {
            JsonNode rules = client.getIdentityJson(path + "?per_page=" + PAGE_SIZE + "&page=" + page);
            if (!rules.isArray()) throw new Unreadable("The rules of the target branch were not a list");
            for (JsonNode rule : rules) {
                String type = rule.path("type").isTextual() ? rule.path("type").asText() : "";
                if (type.isBlank()) throw new Unreadable("A rule of the target branch named no type");
                if (WORKFLOWS.equals(type)) throw new Unreadable("The target branch requires workflows, whose checks"
                        + " cannot be named before they report");
                if (RULE.equals(type)) ruleContexts(rule, required);
            }
            if (rules.size() < PAGE_SIZE) return;
        }
        throw new Unreadable("The target branch has more rules than " + PAGES + " pages");
    }

    private static void ruleContexts(JsonNode rule, Set<Required> required) {
        JsonNode checks = rule.path("parameters").path(RULE);
        if (!checks.isArray()) throw new Unreadable("A required status checks rule named no checks");
        for (JsonNode check : checks) {
            required.add(new Required(context(check), app(check, "integration_id")));
        }
    }

    /**
     * Classic protection. An unprotected branch requires nothing. A protected one whose answer has no protection object
     * says nothing either way, so it is unreadable; an object without required status checks requires none.
     */
    private static void protection(JsonNode branch, Set<Required> required) {
        if (!branch.path("protected").isBoolean()) throw new Unreadable("The branch read carried no protected flag");
        if (!branch.path("protected").asBoolean()) return;
        JsonNode protection = branch.path("protection");
        if (!protection.isObject()) throw new Unreadable("The protected branch's protection could not be read");
        JsonNode checks = protection.path(RULE);
        if (checks.isMissingNode() || checks.isNull() || "off".equals(checks.path("enforcement_level").asText())) return;
        if (checks.path("checks").isArray() && !checks.path("checks").isEmpty()) {
            for (JsonNode check : checks.path("checks")) required.add(new Required(context(check), app(check, "app_id")));
            return;
        }
        if (!checks.path("contexts").isArray()) throw new Unreadable("The branch's required checks named no contexts");
        for (JsonNode context : checks.path("contexts")) {
            if (!context.isTextual() || context.asText().isBlank()) throw new Unreadable("A required context was blank");
            required.add(new Required(context.asText(), null));
        }
    }

    private static String context(JsonNode check) {
        String context = check.path("context").asText("");
        if (context.isBlank()) throw new Unreadable("A required status check named no context");
        return context;
    }

    /**
     * The pinned app, or null for any source; GitHub writes no pin as absent, null, or a negative id. Any other shape
     * is unreadable: read as no pin, it would let another app's check of that name meet the requirement.
     */
    private static Long app(JsonNode check, String field) {
        JsonNode app = check.path(field);
        if (app.isMissingNode() || app.isNull()) return null;
        if (!app.isIntegralNumber()) throw new Unreadable("A required status check pinned an app that is not a number");
        return app.asLong() > 0 ? app.asLong() : null;
    }
}
