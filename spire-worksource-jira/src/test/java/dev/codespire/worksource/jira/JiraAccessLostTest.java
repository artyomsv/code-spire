package dev.codespire.worksource.jira;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.jira.JiraConfig;
import dev.codespire.worksource.*;
import java.net.URI;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** The adapter's fixed reasons keep whether the tracker refused access or only failed. */
class JiraAccessLostTest {
    private static final String PROJECT = "/rest/api/2/project/TEST";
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

    @ParameterizedTest
    @ValueSource(strings = {"Cloud", "Server", "Data Center"})
    void onlyDirectTicketRefusalsIdentifyMissingOrGoneTickets(String deployment) {
        new TicketRefusalContract(configured(deployment), issue(),
                response -> api.stubFor(get(urlPathEqualTo("/rest/api/2/issue/50001")).willReturn(response))).verify();
    }

    /** {@code lost} is for a read of a ticket or of the list, {@code lostElsewhere} for a read of anything else. */
    @ParameterizedTest
    @CsvSource({"401,true,true", "403,true,true", "404,true,true", "410,true,false", "429,false,false", "503,false,false"})
    void everyReadSaysWhetherAccessIsLost(int status, boolean lost, boolean lostElsewhere) {
        api.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(status)));
        JiraWorkSource source = configured("Cloud");
        WorkIssueLocation issue = issue();

        assertEquals(lost, assertInstanceOf(WorkSource.Fetch.Unavailable.class, source.fetch(issue)).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.listedIssues(null)).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.resolve("TEST-42")).accessLost());
        assertEquals(lostElsewhere, assertThrows(WorkSourceException.class, () -> source.labelEvents(issue, null)).accessLost());
        assertEquals(lostElsewhere, assertThrows(WorkSourceException.class, () -> source.activities(issue, null)).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.findComment(issue, "TEST-text", "TEST-effect")).accessLost());

        api.stubFor(get(urlEqualTo(PROJECT)).willReturn(aResponse().withStatus(status)));
        assertEquals(lostElsewhere, assertThrows(WorkSourceException.class, this::open).accessLost());
    }

    private JiraWorkSource configured(String deployment) {
        api.stubFor(get(urlEqualTo(PROJECT)).willReturn(okJson("{\"id\":\"10001\",\"key\":\"TEST\"}")));
        api.stubFor(get(urlEqualTo("/rest/api/2/serverInfo")).willReturn(okJson("{\"deploymentType\":\"" + deployment + "\"}")));
        return open();
    }

    private WorkIssueLocation issue() {
        return new WorkIssueLocation(new WorkIssueRef(WorkSourceType.JIRA, api.baseUrl(), "10001", "50001"), "TEST-42",
                URI.create(api.baseUrl() + "/browse/TEST-42"));
    }

    private JiraWorkSource open() {
        return new JiraWorkSource(new JiraConfig(api.baseUrl(), "basic", "TEST-account@example.invalid", "TEST-token", Set.of("TEST")),
                new ObjectMapper(), "10001", "TEST");
    }
}
