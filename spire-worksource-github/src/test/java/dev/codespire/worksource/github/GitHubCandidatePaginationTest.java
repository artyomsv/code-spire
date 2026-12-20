package dev.codespire.worksource.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.github.GitHubIssueConfig;
import dev.codespire.worksource.WorkSourceException;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

class GitHubCandidatePaginationTest {
    private static final String ROOT = "/api/v3";
    private static final String NAME = "TEST-owner/TEST-repo";
    private static final String REPO = ROOT + "/repos/" + NAME;
    private static final String ISSUES = ROOT + "/repositories/10001/issues";
    private final WireMockServer api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    private GitHubWorkSource source;

    @BeforeEach void setup() {
        api.start();
        api.stubFor(get(urlEqualTo(REPO)).willReturn(okJson("""
                {"id":10001,"full_name":"TEST-owner/TEST-repo","html_url":"https://github.example.test/TEST-owner/TEST-repo"}
                """)));
        var config = new GitHubIssueConfig(api.baseUrl() + ROOT, "bearer", "TEST-token", Set.of(NAME));
        source = new GitHubWorkSource(config, new ObjectMapper(), "10001", NAME);
    }

    @AfterEach void stop() { api.stop(); }

    private void link(String target) {
        api.stubFor(get(urlPathEqualTo(REPO + "/issues")).willReturn(okJson("[]")
                .withHeader("Link", "<" + target + ">; rel=\"next\"")));
    }

    @Test void bothPathsIncludeTheConfiguredApiRoot() {
        link(api.baseUrl() + ISSUES + "?page=2");
        assertEquals("2", source.candidates(null).nextCursor());
        link(api.baseUrl() + REPO + "/issues?page=2");
        assertEquals("2", source.candidates(null).nextCursor());
    }

    @Test void aCommaInsideTheLinkIsNotASeparator() {
        api.stubFor(get(urlPathEqualTo(REPO + "/issues")).willReturn(okJson("[]").withHeader("Link",
                "<" + api.baseUrl() + ISSUES + "?page=2&after=TEST-part,TEST-rest>; rel=\"next\", "
                        + "<" + api.baseUrl() + ISSUES + "?page=1&after=TEST-a,TEST-b>; rel=\"prev\"")));
        assertEquals("2", source.candidates(null).nextCursor());
    }

    @Test void linkValuesSplitOnlyBetweenValues() {
        assertEquals(java.util.List.of("<a?x=1,2>; rel=\"next\"", " <b>; rel=\"p,q\""),
                GitHubWorkSource.linkValues("<a?x=1,2>; rel=\"next\", <b>; rel=\"p,q\""));
    }

    @Test void aPaginationRefusalKeepsItsOwnReason() {
        link(api.baseUrl() + ISSUES + "?page=2&page=3");
        assertEquals("Ambiguous page number.",
                assertThrows(WorkSourceException.class, () -> source.candidates(null)).getMessage());
    }

    @Test void aTransportFailureKeepsTheGenericReason() {
        api.stubFor(get(urlPathEqualTo(REPO + "/issues")).willReturn(aResponse().withStatus(403)));
        assertEquals("GitHub issue candidates could not be read completely.",
                assertThrows(WorkSourceException.class, () -> source.candidates(null)).getMessage());
    }

    @Test void aPercentEncodedApiRootIsComparedAsConfigured() {
        api.stubFor(get(urlPathMatching(".*/repos/TEST-owner/TEST-repo")).willReturn(okJson("""
                {"id":10001,"full_name":"TEST-owner/TEST-repo","html_url":"https://github.example.test/TEST-owner/TEST-repo"}
                """)));
        String encoded = "/%61pi/v3";
        var config = new GitHubIssueConfig(api.baseUrl() + encoded, "bearer", "TEST-token", Set.of(NAME));
        GitHubWorkSource proxied = new GitHubWorkSource(config, new ObjectMapper(), "10001", NAME);
        for (String root : java.util.List.of(encoded, "/api/v3", "/%61%70i/v3"))
            for (String endpoint : java.util.List.of("/repos/" + NAME + "/issues", "/repositories/10001/issues")) {
                proxiedLink(root + endpoint);
                assertEquals("2", proxied.candidates(null).nextCursor(), root + endpoint);
            }
        for (String outside : java.util.List.of("/%2Fpi/v3/repos/" + NAME + "/issues", "/api/v3/repos/TEST-owner/TEST-rep%6F/issues",
                "/api/v4/repositories/10001/issues", "/repositories/10001/issues")) {
            proxiedLink(outside);
            assertThrows(WorkSourceException.class, () -> proxied.candidates(null), outside);
        }
    }

    private void proxiedLink(String path) {
        api.stubFor(get(urlPathMatching(".*/repos/TEST-owner/TEST-repo/issues")).willReturn(okJson("[]")
                .withHeader("Link", "<" + api.baseUrl() + path + "?page=2>; rel=\"next\"")));
    }

    @Test void aUtf8EscapedRootPagesInEitherHexCase() {
        api.stubFor(get(urlPathMatching(".*/repos/TEST-owner/TEST-repo")).willReturn(okJson("""
                {"id":10001,"full_name":"TEST-owner/TEST-repo","html_url":"https://github.example.test/TEST-owner/TEST-repo"}
                """)));
        var config = new GitHubIssueConfig(api.baseUrl() + "/caf%C3%A9/api/v3", "bearer", "TEST-token", Set.of(NAME));
        GitHubWorkSource cafe = new GitHubWorkSource(config, new ObjectMapper(), "10001", NAME);
        for (String root : java.util.List.of("/caf%C3%A9/api/v3", "/caf%c3%a9/api/v3")) {
            proxiedLink(root + "/repos/" + NAME + "/issues");
            assertEquals("2", cafe.candidates(null).nextCursor(), root);
        }
        proxiedLink("/caf%C3%A8/api/v3/repos/" + NAME + "/issues");
        assertThrows(WorkSourceException.class, () -> cafe.candidates(null));
    }

    @Test void anEmptyLinkElementIsSkipped() {
        api.stubFor(get(urlPathEqualTo(REPO + "/issues")).willReturn(okJson("[]").withHeader("Link",
                ", <" + api.baseUrl() + ISSUES + "?page=2>; rel=\"next\",,")));
        assertEquals("2", source.candidates(null).nextCursor());
    }

    @Test void aLiteralNonAsciiRootIsTheSameAsItsUtf8Escapes() {
        assertTrue(GitHubWorkSource.sameRoot("/caf%C3%A9/api/v3", "/caf\u00e9/api/v3"));
        assertTrue(GitHubWorkSource.sameRoot("/caf\u00e9/api/v3", "/caf%c3%a9/%61pi/v3"));
        assertFalse(GitHubWorkSource.sameRoot("/caf%C3%A8/api/v3", "/caf\u00e9/api/v3"));
        assertFalse(GitHubWorkSource.sameRoot("/caf%C3%A9%2Fapi/v3", "/caf\u00e9/api/v3"));
    }

    @Test void asciiPathEncodesOnlyNonAscii() {
        assertEquals("/caf%C3%A9/%2f/a", GitHubWorkSource.asciiPath("/caf\u00e9/%2f/a"));
        assertEquals("/%F0%9F%98%80", GitHubWorkSource.asciiPath("/\uD83D\uDE00"));
    }

    @Test void onlyUnreservedEscapesAreDecoded() {
        assertEquals("/api/v3", GitHubWorkSource.normalizeUnreserved("/%61%70%69/v3"));
        assertEquals("/a-._~", GitHubWorkSource.normalizeUnreserved("/a%2d%2E%5f%7E"));
        assertEquals("/a%2F%3Fb", GitHubWorkSource.normalizeUnreserved("/a%2f%3Fb"));
        assertEquals("/a%zz%4", GitHubWorkSource.normalizeUnreserved("/a%zz%4"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/repositories/10001/issues", "/repos/TEST-owner/TEST-repo/issues",
            "/api/v3/repos/TEST-owner/TEST-other/issues", ISSUES + "/", ISSUES + "/42", ISSUES + "%2F42",
            "/api/v3/repositories/010001/issues", "/api/v3/repositories/10001%2Fissues"})
    void rejectsOtherPaths(String path) {
        link(api.baseUrl() + path + "?page=2");
        assertThrows(WorkSourceException.class, () -> source.candidates(null));
    }

    @Test void numericLinksStillRequireTheSameOriginAndNoCredentialsOrFragment() {
        String suffix = ISSUES + "?page=2";
        link("https://foreign.example.test" + suffix);
        assertThrows(WorkSourceException.class, () -> source.candidates(null));
        link(api.baseUrl().replace("://", "://TEST-user@") + suffix);
        assertThrows(WorkSourceException.class, () -> source.candidates(null));
        link(api.baseUrl() + suffix + "#TEST-fragment");
        assertThrows(WorkSourceException.class, () -> source.candidates(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "?after=TEST", "?page", "?page=", "?page=0", "?page=-2", "?page=+2",
            "?page=02", "?page=2.0", "?page=2147483648", "?page=1", "?page=3", "?page=2&page",
            "?page=2&%70age=2", "?page=2&page=2", "?page=2&page=3"})
    void requiresOneCanonicalConsecutivePage(String query) {
        link(api.baseUrl() + ISSUES + query);
        assertThrows(WorkSourceException.class, () -> source.candidates(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0", "-1", "02", "+2", "2.0", "2147483648", "2&after=TEST"})
    void invalidStoredCoordinatesFailBeforeListing(String cursor) {
        api.stubFor(get(urlPathEqualTo(REPO + "/issues")).willReturn(okJson("[]")));
        assertThrows(WorkSourceException.class, () -> source.candidates(cursor));
        api.verify(0, getRequestedFor(urlPathEqualTo(REPO + "/issues")));
    }
}
