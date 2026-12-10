package dev.codespire.orchestrator.dashboard;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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
    void noOriginIsNoneNeverAGuess() {
        assertNull(DashboardAuthorQueries.origin("gitlab", null, null));
        assertNull(DashboardAuthorQueries.origin("gitlab", null, "ftp://TEST-a.invalid"));
    }

    @Test
    void anOriginARequestNamesIsSpelledAsTheRowsAre() {
        assertEquals("https://test-a.invalid", DashboardScope.canonicalOrigin("HTTPS://TEST-a.invalid:0443"));
        assertEquals("https://test-a.invalid", DashboardScope.canonicalOrigin("https://TEST-a.invalid/"));
        assertEquals("http://test-a.invalid:8080", DashboardScope.canonicalOrigin("http://TEST-a.invalid:08080"));
        assertNull(DashboardScope.canonicalOrigin("https://TEST-user:TEST-secret@TEST-a.invalid"));
        assertNull(DashboardScope.canonicalOrigin("https://TEST-a.invalid/group"));
        assertNull(DashboardScope.canonicalOrigin("ftp://TEST-a.invalid"));
    }
}
