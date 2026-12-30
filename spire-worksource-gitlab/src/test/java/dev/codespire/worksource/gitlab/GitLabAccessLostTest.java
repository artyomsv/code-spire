package dev.codespire.worksource.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.gitlab.GitLabIssueConfig;
import dev.codespire.worksource.WorkSource.Fetch;
import dev.codespire.worksource.*;
import java.net.URI;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** The adapter's fixed reasons keep whether the forge refused access or only failed. */
class GitLabAccessLostTest {
    private static final String PROJECT = "/api/v4/projects/TEST-group%2FTEST-repo";
    private WireMockServer api;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    @Test
    void onlyDirectTicketRefusalsIdentifyMissingOrGoneTickets() {
        GitLabWorkSource source = configured();
        WorkIssueLocation issue = issue();
        assertRead(source, issue, new Answer(404, Fetch.Refusal.NOT_FOUND));
        assertRead(source, issue, new Answer(410, Fetch.Refusal.GONE));
        assertRead(source, issue, new Answer(401, Fetch.Refusal.ACCESS_DENIED));
        assertRead(source, issue, new Answer(403, Fetch.Refusal.ACCESS_DENIED));
        assertRead(source, issue, new Answer(503, Fetch.Refusal.NONE));
        assertRead(source, issue, new Answer(200, Fetch.Refusal.NONE));
        assertLimited(source, issue, 403);
        assertLimited(source, issue, 429);
    }

    private record Answer(int status, Fetch.Refusal expected) {}

    private void assertRead(WorkSource source, WorkIssueLocation issue, Answer answer) {
        api.stubFor(get(urlPathEqualTo("/api/v4/projects/10001/issues/42")).willReturn(aResponse()
                .withStatus(answer.status()).withHeader("Content-Type", "application/json")
                .withBody("{\"message\":\"TEST-private HTTP 404 or 410\"}")));

        Fetch.Unavailable result = assertInstanceOf(Fetch.Unavailable.class, source.fetch(issue));
        assertEquals(answer.expected(), result.refusal());
        assertEquals(answer.expected() != Fetch.Refusal.NONE, result.accessLost());
        assertNull(result.retryAt());
        assertFalse(result.reason().contains("TEST-private"));
    }

    private void assertLimited(WorkSource source, WorkIssueLocation issue, int status) {
        api.stubFor(get(urlPathEqualTo("/api/v4/projects/10001/issues/42")).willReturn(aResponse()
                .withStatus(status).withHeader("Retry-After", "120")));

        Fetch.Unavailable result = assertInstanceOf(Fetch.Unavailable.class, source.fetch(issue));
        assertEquals(Fetch.Refusal.NONE, result.refusal());
        assertFalse(result.accessLost());
        assertNotNull(result.retryAt());
    }

    /** {@code lost} is for a read of a ticket or of the list, {@code lostElsewhere} for a read of anything else. */
    @ParameterizedTest
    @CsvSource({"401,true,true", "403,true,true", "404,true,true", "410,true,false", "429,false,false", "503,false,false"})
    void everyReadSaysWhetherAccessIsLost(int status, boolean lost, boolean lostElsewhere) {
        api.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(status)));
        GitLabWorkSource source = configured();
        WorkIssueLocation issue = issue();

        assertEquals(lost, assertInstanceOf(WorkSource.Fetch.Unavailable.class, source.fetch(issue)).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.listedIssues(null)).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.resolve("42")).accessLost());
        assertEquals(lostElsewhere, assertThrows(WorkSourceException.class, () -> source.labelEvents(issue, null)).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.findComment(issue, "TEST-text", "TEST-effect")).accessLost());

        api.stubFor(get(urlEqualTo(PROJECT)).willReturn(aResponse().withStatus(status)));
        assertEquals(lostElsewhere, assertThrows(WorkSourceException.class, this::open).accessLost());
    }

    private GitLabWorkSource configured() {
        api.stubFor(get(urlEqualTo(PROJECT)).willReturn(okJson("{\"id\":10001,\"path_with_namespace\":\"TEST-group/TEST-repo\",\"web_url\":\""
                + api.baseUrl() + "/TEST-group/TEST-repo\"}")));
        return open();
    }

    private WorkIssueLocation issue() {
        return new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITLAB, api.baseUrl(), "10001", "50001"), "42",
                URI.create(api.baseUrl() + "/TEST-group/TEST-repo/-/issues/42"));
    }

    private GitLabWorkSource open() {
        return new GitLabWorkSource(new GitLabIssueConfig(api.baseUrl(), "bearer", "TEST-token", Set.of("TEST-group/TEST-repo")),
                new ObjectMapper(), "10001", "TEST-group/TEST-repo");
    }
}
