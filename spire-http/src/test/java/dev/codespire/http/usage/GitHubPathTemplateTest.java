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
