package dev.codespire.worksource.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.gitlab.GitLabIssueConfig;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkSourceException;
import dev.codespire.worksource.WorkSourceType;
import java.net.URI;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A note that was open when GitLab sent it can lose readers before its reply is written. */
class GitLabReplyTest {
    private static final String SCOPE = "TEST-group/TEST-repo";
    private static final String ISSUE = "/api/v4/projects/10001/issues/42";
    private static final String ANSWERED = ISSUE + "/notes/17";
    private static final WorkSource.Reply REPLY = new WorkSource.Reply("17", "TEST-text", "TEST-effect");
    private final ObjectMapper mapper = new ObjectMapper();
    private WireMockServer api;
    private GitLabWorkSource source;
    private WorkIssueLocation issue;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        api.stubFor(get(urlEqualTo("/api/v4/projects/TEST-group%2FTEST-repo")).willReturn(okJson("{\"id\":10001,\"path_with_namespace\":\""
                + SCOPE + "\",\"web_url\":\"" + api.baseUrl() + "/" + SCOPE + "\"}")));
        source = new GitLabWorkSource(new GitLabIssueConfig(api.baseUrl(), "bearer", "TEST-token", Set.of(SCOPE)), mapper, "10001", SCOPE);
        issue = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITLAB, api.baseUrl(), "10001", "50001"), "42",
                URI.create(api.baseUrl() + "/" + SCOPE + "/-/issues/42"));
        ticket(open());
        api.stubFor(get(urlEqualTo(ISSUE + "/notes?sort=asc&order_by=created_at&per_page=100&page=1"))
                .willReturn(okJson("[]").withHeader("X-Next-Page", "")));
        api.stubFor(post(urlEqualTo(ISSUE + "/notes")).willReturn(okJson("{\"id\":70001}")));
        answered(note());
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    @Test
    void anOpenNoteIsAnsweredAndAskedAboutLast() {
        api.resetRequests();

        assertEquals("70001", source.reply(issue, REPLY));

        List<String> calls = api.getAllServeEvents().reversed().stream()
                .map(call -> call.getRequest().getMethod() + " " + call.getRequest().getUrl()).toList();
        assertEquals(List.of("GET " + ANSWERED, "POST " + ISSUE + "/notes"), calls.subList(calls.size() - 2, calls.size()), calls.toString());
    }

    /** An older GitLab does not send {@code internal}. */
    @Test
    void anOpenNoteOfAnOlderGitLabIsAnswered() {
        answered(mapper.createObjectNode().put("id", 17).put("confidential", false));
        assertEquals("70001", source.reply(issue, REPLY));
    }

    @Test
    void aNoteThatIsNotKnownToBeOpenIsNotAnswered() {
        for (ObjectNode closed : List.of(note().put("internal", true), note().put("confidential", true), note().put("id", 18),
                mapper.createObjectNode().put("id", 17))) {
            answered(closed);
            notWritten();
        }
    }

    @Test
    void aNoteOnATicketThatBecameConfidentialIsNotAnswered() {
        ObjectNode unknown = open();
        unknown.remove("confidential");
        for (ObjectNode ticket : List.of(open().put("confidential", true), unknown)) {
            ticket(ticket);
            notWritten();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 410})
    void aNoteThatCannotBeReadIsNotAnswered(int status) {
        api.stubFor(get(urlEqualTo(ANSWERED)).willReturn(aResponse().withStatus(status)));
        notWritten();
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void aFaultThatMayPassIsTriedAgain(int status) {
        api.stubFor(get(urlEqualTo(ANSWERED)).willReturn(aResponse().withStatus(status)));

        WorkSourceException fault = assertThrows(WorkSourceException.class, () -> source.reply(issue, REPLY));

        assertTrue(fault.nothingWritten());
        api.verify(0, postRequestedFor(urlEqualTo(ISSUE + "/notes")));
        answered(note());
        assertEquals("70001", source.reply(issue, REPLY));
    }

    private void notWritten() {
        assertNull(source.reply(issue, REPLY));
        api.verify(0, postRequestedFor(urlEqualTo(ISSUE + "/notes")));
    }

    private ObjectNode open() {
        ObjectNode ticket = mapper.createObjectNode().put("id", 50001).put("iid", 42).put("project_id", 10001).put("title", "TEST-ticket")
                .put("state", "opened").put("updated_at", "2026-09-13T12:00:00.000Z").put("confidential", false);
        ticket.putArray("labels");
        return ticket;
    }

    private void ticket(ObjectNode ticket) {
        api.stubFor(get(urlEqualTo(ISSUE)).willReturn(okJson(ticket.toString())));
    }

    private ObjectNode note() {
        return mapper.createObjectNode().put("id", 17).put("body", "/reject").put("internal", false).put("confidential", false);
    }

    private void answered(ObjectNode note) {
        api.stubFor(get(urlEqualTo(ANSWERED)).willReturn(okJson(note.toString())));
    }
}
