package dev.codespire.worksource.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.gitlab.GitLabIssueConfig;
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
        new TicketRefusalContract(configured(), issue(),
                response -> api.stubFor(get(urlPathEqualTo("/api/v4/projects/10001/issues/42")).willReturn(response))).verify();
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
