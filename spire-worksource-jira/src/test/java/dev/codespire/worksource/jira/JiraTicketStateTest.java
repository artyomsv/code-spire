package dev.codespire.worksource.jira;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.jira.JiraConfig;
import dev.codespire.worksource.*;
import java.net.URI;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

class JiraTicketStateTest {
    private static final String PROJECT = "/rest/api/2/project/TEST";
    private WireMockServer api;

    private static final String PATH = "/rest/api/2/issue/50001?fields=project,summary,description,status,labels,updated";
    private JiraWorkSource source;
    private WorkIssueLocation issue;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        api.stubFor(get(urlEqualTo(PROJECT)).willReturn(okJson("{\"id\":\"10001\",\"key\":\"TEST\"}")));
        api.stubFor(get(urlEqualTo("/rest/api/2/serverInfo")).willReturn(okJson("{\"deploymentType\":\"Cloud\"}")));
        source = open();
        issue = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.JIRA, api.baseUrl(), "10001", "50001"), "TEST-42",
                URI.create(api.baseUrl() + "/browse/TEST-42"));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private JiraWorkSource open() {
        return new JiraWorkSource(new JiraConfig(api.baseUrl(), "basic", "TEST-account@example.invalid", "TEST-token", Set.of("TEST")),
                new ObjectMapper(), "10001", "TEST");
    }

    private WorkSource.Fetch fetch(String json) {
        api.stubFor(get(urlEqualTo(PATH)).willReturn(okJson(json)));
        return source.fetch(issue);
    }

    private WorkTicket found(String json) {
        return assertInstanceOf(WorkSource.Fetch.Found.class, fetch(json)).ticket();
    }

    private void unavailable(String json) {
        assertInstanceOf(WorkSource.Fetch.Unavailable.class, fetch(json));
    }

    private String ticket(String status) {
        return """
                {"id":"50001","key":"TEST-42","fields":{"project":{"id":"10001"},"summary":"TEST-ticket",
                 "labels":[],"status":%s}}
                """.formatted(status);
    }

    @Test
    void categoryDeterminesStateAndNameRemainsAvailableForDisplay() {
        WorkTicket open = found(ticket("""
                {"name":"Done","statusCategory":{"key":"indeterminate"}}
                """));
        assertEquals("Done", open.trackerStatus());
        assertEquals(WorkTicket.State.OPEN, open.state());
        assertEquals(WorkTicket.State.OPEN, found(ticket("""
                {"name":"Ready","statusCategory":{"key":"new"}}
                """)).state());
        WorkTicket closed = found(ticket("""
                {"name":"Terminé","statusCategory":{"key":"done"}}
                """));
        assertEquals("Terminé", closed.trackerStatus());
        assertEquals(WorkTicket.State.CLOSED, closed.state());
    }

    @Test
    void missingMalformedAndUnrecognizedCategoriesAreUnknown() {
        assertEquals(WorkTicket.State.UNKNOWN, found(ticket("{\"name\":\"Done\"}")).state());
        assertEquals(WorkTicket.State.UNKNOWN, found(ticket("""
                {"name":"Done","statusCategory":{"key":"undefined"}}
                """)).state());
        assertEquals(WorkTicket.State.UNKNOWN, found(ticket("""
                {"name":"Done","statusCategory":{"key":["done"]}}
                """)).state());
    }

    @Test
    void aFailedReadCannotConfirmClosureEvenWithAClosedBody() {
        String body = ticket("{\"statusCategory\":{\"key\":\"done\"}}");
        api.stubFor(get(urlEqualTo(PATH)).willReturn(okJson(body).withStatus(403)));
        assertInstanceOf(WorkSource.Fetch.Unavailable.class, source.fetch(issue));
        api.stubFor(get(urlEqualTo(PATH)).willReturn(okJson(body)));
        assertEquals(WorkTicket.State.CLOSED, assertInstanceOf(WorkSource.Fetch.Found.class, source.fetch(issue)).ticket().state());
    }

    @Test
    void requiresOneMatchingIssue() {
        String closed = ticket("""
                {"name":"Done","statusCategory":{"key":"done"}}
                """);
        unavailable(closed.replace("50001", "50002"));
        unavailable(closed.replace("10001", "10002"));
        unavailable(closed.replace("TEST-42", "OTHER-42"));
        unavailable(ticket("""
                {"name":"Done","statusCategory":{"key":"new","key":"done"}}
                """));
    }
}
