package dev.codespire.orchestrator.provider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The links a screen shows to a pull request's comments (artyomsv/code-spire#624). */
class ProviderTypesLinksTest {

    private static final String PULL = "https://forge.example.test/TEST-owner/TEST-repo/pull/901";

    @Test
    void aCommentIsAddressedOnThePageTheForgeReported() {
        assertEquals(PULL + "#discussion_r9001", ProviderTypes.commentUrl("github", PULL, "9001"));
        assertEquals(PULL + "#discussion_r9001", ProviderTypes.commentUrl("github", PULL + "/", "9001"));
        assertEquals(PULL + "/_/diff#comment-9001", ProviderTypes.commentUrl("bitbucket-cloud", PULL, "9001"));
    }

    @Test
    void aForgeWhoseThreadsHaveNoAddressGivesNoLink() {
        assertNull(ProviderTypes.commentUrl("gitlab", PULL, "9001"));
        assertNull(ProviderTypes.commentUrl("TEST-forge", PULL, "9001"));
        assertNull(ProviderTypes.commentUrl(null, PULL, "9001"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "TEST-thread", "9001/../..", "9001\"", "9001 ", "-1", "123456789012345678901"})
    void onlyANumberBecomesPartOfAnAddress(String threadRef) {
        assertNull(ProviderTypes.commentUrl("github", PULL, threadRef));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "javascript:alert(1)", "data:text/html,TEST", "/TEST-owner/TEST-repo/pull/901", "https:901", "not an address"})
    void onlyAWebAddressBecomesALink(String url) {
        assertNull(ProviderTypes.webLink(url));
        assertNull(ProviderTypes.commentUrl("github", url, "9001"));
    }

    @Test
    void aPageWithAQueryOrAFragmentGetsNoCommentAddress() {
        assertNull(ProviderTypes.commentUrl("github", PULL + "?TEST=1", "9001"));
        assertNull(ProviderTypes.commentUrl("github", PULL + "#TEST", "9001"));
        assertEquals(PULL + "#TEST", ProviderTypes.webLink(PULL + "#TEST"));
    }
}
