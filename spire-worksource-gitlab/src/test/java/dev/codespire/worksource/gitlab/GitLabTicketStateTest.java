package dev.codespire.worksource.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.gitlab.GitLabIssueConfig;
import dev.codespire.worksource.*;
import java.net.URI;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

class GitLabTicketStateTest {
    private static final String PROJECT = "/api/v4/projects/TEST-group%2FTEST-repo";
    private WireMockServer api;

    private static final String PATH = "/api/v4/projects/10001/issues/42";
    private GitLabWorkSource source;
    private WorkIssueLocation issue;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        api.stubFor(get(urlEqualTo(PROJECT)).willReturn(okJson("{\"id\":10001,\"path_with_namespace\":\"TEST-group/TEST-repo\",\"web_url\":\""
                + api.baseUrl() + "/TEST-group/TEST-repo\"}")));
        source = open();
        issue = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITLAB, api.baseUrl(), "10001", "50001"), "42",
                URI.create(api.baseUrl() + "/TEST-group/TEST-repo/-/issues/42"));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private GitLabWorkSource open() {
        return new GitLabWorkSource(new GitLabIssueConfig(api.baseUrl(), "bearer", "TEST-token", Set.of("TEST-group/TEST-repo")),
                new ObjectMapper(), "10001", "TEST-group/TEST-repo");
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

    private String ticket(String fields) {
        return """
                {"id":50001,"iid":42,"project_id":10001,"labels":[],"title":"TEST-ticket"%s}
                """.formatted(fields);
    }

    @Test
    void onlyExactIssueStatesAreKnown() {
        WorkTicket opened = found(ticket(",\"state\":\"opened\""));
        assertEquals("opened", opened.trackerStatus());
        assertEquals(WorkTicket.State.OPEN, opened.state());
        assertEquals(WorkTicket.State.CLOSED, found(ticket(",\"state\":\"closed\"")).state());
        assertEquals(WorkTicket.State.UNKNOWN, found(ticket(",\"state\":\"open\"")).state());
        assertEquals(WorkTicket.State.UNKNOWN, found(ticket("")).state());
        assertEquals(WorkTicket.State.UNKNOWN, found(ticket(",\"state\":[\"closed\"]")).state());
    }

    @Test
    void aFailedReadCannotConfirmClosureEvenWithAClosedBody() {
        String body = ticket(",\"state\":\"closed\"");
        api.stubFor(get(urlEqualTo(PATH)).willReturn(okJson(body).withStatus(403)));
        assertInstanceOf(WorkSource.Fetch.Unavailable.class, source.fetch(issue));
        api.stubFor(get(urlEqualTo(PATH)).willReturn(okJson(body)));
        assertEquals(WorkTicket.State.CLOSED, assertInstanceOf(WorkSource.Fetch.Found.class, source.fetch(issue)).ticket().state());
    }

    @Test
    void requiresOneMatchingIssue() {
        String closed = ticket(",\"state\":\"closed\"");
        unavailable(closed.replace("50001", "50002"));
        unavailable(closed.replace("10001", "10002"));
        unavailable(closed.replace("42", "43"));
        unavailable(ticket(",\"state\":\"closed\",\"source_branch\":\"TEST-branch\""));
        unavailable(ticket(",\"state\":\"opened\",\"state\":\"closed\""));
    }
}
