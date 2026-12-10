package dev.codespire.orchestrator.dashboard;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which forge origin an author is counted under: two self-hosted forges can each have an account 42. */
class DashboardAuthorQueriesTest {

    @Test
    void aRegisteredReviewUsesTheRegistrysOrigin() {
        assertEquals("https://TEST-registry.invalid",
                DashboardAuthorQueries.origin("gitlab", "https://TEST-registry.invalid", "https://TEST-other.invalid"));
    }

    @Test
    void anUnregisteredReviewTakesItsPullRequestAddressOrigin() {
        assertEquals("https://test-a.invalid", DashboardAuthorQueries.origin("gitlab", null, "https://TEST-a.invalid"));
        assertEquals("https://api.github.com", DashboardAuthorQueries.origin("github", null, "https://github.com"),
                "the same origin the repository history bridge registers");
    }

    @Test
    void noOriginIsEmptyNeverAGuess() {
        assertEquals("", DashboardAuthorQueries.origin("gitlab", null, null));
        assertEquals("", DashboardAuthorQueries.origin("gitlab", null, "ftp://TEST-a.invalid"));
    }
}
