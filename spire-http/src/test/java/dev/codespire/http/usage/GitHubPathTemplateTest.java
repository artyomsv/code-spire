package dev.codespire.http.usage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GitHubPathTemplateTest {

    @Test
    void namesAndNumbersBecomePlaceholdersAndTheQueryIsDropped() {
        assertEquals("/repos/{}/{}/pulls/{}/files",
                GitHubPathTemplate.of("/repos/acme/web/pulls/17/files?per_page=100&page=2"));
    }

    @Test
    void aRequestToRunFailedJobsAgainIsNamed() {
        assertEquals("/repos/{}/{}/actions/runs/{}/rerun-failed-jobs",
                GitHubPathTemplate.of("/repos/acme/web/actions/runs/17/rerun-failed-jobs"));
    }

    @Test
    void aFilePathOfAnyDepthIsOnePlaceholder() {
        assertEquals("/repos/{}/{}/contents/{}",
                GitHubPathTemplate.of("/repos/acme/web/contents/src/main/Secret.java?ref=feature/x"));
    }

    @Test
    void aFilePathThatHoldsAKnownWordStillLeaksNothing() {
        assertEquals("/repos/{}/{}/contents/{}", GitHubPathTemplate.of("/repos/acme/web/contents/docs/issues/pulls"));
    }

    @Test
    void aLabelNameNeverReachesTheTemplate() {
        assertEquals("/repos/{}/{}/labels/{}", GitHubPathTemplate.of("/repos/acme/web/labels/review:%20approved"));
    }

    @Test
    void aBranchNameWithASlashNeverReachesTheTemplate() {
        assertEquals("/repos/{}/{}/commits/{}/{}/check-runs",
                GitHubPathTemplate.of("/repos/acme/web/commits/release/2.0/check-runs"));
    }

    @Test
    void aRepositoryOrOwnerNamedLikeAGitHubWordIsStillAPlaceholder() {
        assertEquals("/repos/{}/{}/pulls/{}", GitHubPathTemplate.of("/repos/acme/contents/pulls/7"));
        assertEquals("/repos/{}/{}/pulls/{}", GitHubPathTemplate.of("/repos/actions/checkout/pulls/7"));
        assertEquals("/repos/{}/{}", GitHubPathTemplate.of("/repos/issues/labels"));
    }

    @Test
    void aLabelBranchOrUserNamedLikeAGitHubWordIsStillAPlaceholder() {
        assertEquals("/repos/{}/{}/labels/{}", GitHubPathTemplate.of("/repos/acme/web/labels/comments"));
        assertEquals("/repos/{}/{}/branches/{}", GitHubPathTemplate.of("/repos/acme/web/branches/issues"));
        assertEquals("/repos/{}/{}/commits/{}/status", GitHubPathTemplate.of("/repos/acme/web/commits/pulls/status"));
        assertEquals("/users/{}", GitHubPathTemplate.of("/users/actions"));
        assertEquals("/repos/{}/{}/collaborators/{}/permission",
                GitHubPathTemplate.of("/repos/acme/web/collaborators/labels/permission"));
    }

    @Test
    void theWordAfterANameIsAWordAgain() {
        assertEquals("/repos/{}/{}/issues/{}/labels", GitHubPathTemplate.of("/repos/acme/web/issues/5/labels"));
        assertEquals("/repos/{}/{}/git/refs/heads/{}", GitHubPathTemplate.of("/repos/acme/web/git/refs/heads/main"));
    }

    @Test
    void graphQlIsOneType() {
        assertEquals("/graphql", GitHubPathTemplate.of("/graphql"));
    }

    @Test
    void anUnknownPathKeepsNoSegment() {
        assertEquals("/{}/{}", GitHubPathTemplate.of("/totally/unknown"));
    }

    @Test
    void anEmptyPathIsTheRoot() {
        assertEquals("/", GitHubPathTemplate.of(""));
        assertEquals("/", GitHubPathTemplate.of(null));
    }
}
