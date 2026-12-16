package dev.codespire.arch;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The release-pr workflow pushes and opens its pull request with {@code RELEASE_PR_TOKEN}.
 *
 * <p>GitHub starts no workflow for a push or a pull request made with a workflow's own
 * {@code GITHUB_TOKEN}. A release pull request opened with it would carry no CI result and get no
 * review, and nothing would say so: it would simply wait. And the version a person types must reach
 * the shell only through {@code env}, never as an expression inside {@code run}.
 */
class ReleasePrUsesItsOwnTokenTest {

    private static final String WORKFLOW = ".github/workflows/release-pr.yml";

    private static final String TOKEN = "${{ secrets.RELEASE_PR_TOKEN }}";

    @Test
    void checkoutAndPrUseTheReleaseToken() throws IOException {
        List<String> job = WorkflowJobs.job(RootBuild.read(WORKFLOW), "release-pr");

        assertTrue(WorkflowJobs.indexOf(job, "token: " + TOKEN) >= 0,
                "release-pr's checkout does not use RELEASE_PR_TOKEN, so its push starts no CI");
        assertTrue(WorkflowJobs.indexOf(job, "GH_TOKEN: " + TOKEN) >= 0,
                "release-pr's `gh pr create` does not use RELEASE_PR_TOKEN, so the pull request starts no CI");
    }

    @Test
    void neverUsesGithubToken() throws IOException {
        // Comments explain why the token is not used; only the YAML itself counts.
        String workflow = String.join("\n", RootBuild.read(WORKFLOW).lines()
                .filter(line -> !line.stripLeading().startsWith("#"))
                .toList());

        assertFalse(workflow.contains("GITHUB_TOKEN"), "release-pr names GITHUB_TOKEN; its pull request would get no CI");
        assertFalse(workflow.contains("github.token"), "release-pr names github.token; its pull request would get no CI");
    }

    @Test
    void inputReachesShellOnlyThroughEnv() throws IOException {
        List<String> job = WorkflowJobs.job(RootBuild.read(WORKFLOW), "release-pr");
        Pattern expression = Pattern.compile("\\$\\{\\{");

        List<String> inRun = new ArrayList<>();
        boolean inRunBlock = false;
        int runIndent = 0;
        for (String line : job) {
            int indent = line.length() - line.stripLeading().length();
            if (inRunBlock && !line.isBlank() && indent <= runIndent) {
                inRunBlock = false;
            }
            String trimmed = line.stripLeading();
            if (trimmed.startsWith("run:") || trimmed.startsWith("- run:")) {
                runIndent = indent;
                inRunBlock = true;
            }
            if (inRunBlock && expression.matcher(line).find()) {
                inRun.add(line.strip());
            }
        }
        assertEquals(List.of(), inRun, "release-pr expands an expression inside a run block; pass it through env");
    }
}
