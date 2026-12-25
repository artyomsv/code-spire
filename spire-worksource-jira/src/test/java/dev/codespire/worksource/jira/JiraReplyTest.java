package dev.codespire.worksource.jira;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.jira.JiraConfig;
import dev.codespire.worksource.WorkEffectMarker;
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

/** A comment that was open when the factory read it can be restricted or deleted before its reply is written. */
class JiraReplyTest {
    private static final String ISSUE = "/rest/api/2/issue/50001";
    private static final String COMMENTS = ISSUE + "/comment?startAt=0&maxResults=100&orderBy=created";
    private static final String ANSWERED = ISSUE + "/comment/17";
    private static final WorkSource.Reply REPLY = new WorkSource.Reply("17", "TEST-text", "TEST-effect");
    private final ObjectMapper mapper = new ObjectMapper();
    private WireMockServer api;
    private JiraWorkSource source;
    private WorkIssueLocation issue;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        api.stubFor(get(urlEqualTo("/rest/api/2/project/TEST")).willReturn(okJson("{\"id\":\"10001\",\"key\":\"TEST\"}")));
        api.stubFor(get(urlEqualTo("/rest/api/2/serverInfo")).willReturn(okJson("{\"deploymentType\":\"Cloud\"}")));
        source = new JiraWorkSource(new JiraConfig(api.baseUrl(), "basic", "TEST-account@example.invalid", "TEST-token", Set.of("TEST")),
                mapper, "10001", "TEST");
        issue = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.JIRA, api.baseUrl(), "10001", "50001"), "TEST-42",
                URI.create(api.baseUrl() + "/browse/TEST-42"));
        ObjectNode ticket = mapper.createObjectNode().put("id", "50001").put("key", "TEST-42");
        ObjectNode fields = ticket.putObject("fields").put("summary", "TEST-ticket").put("updated", "2026-09-13T14:00:00.000+0200");
        fields.putObject("project").put("id", "10001");
        fields.putArray("labels");
        api.stubFor(get(urlEqualTo(ISSUE + "?fields=project,summary,description,status,labels,updated")).willReturn(okJson(ticket.toString())));
        written();
        api.stubFor(post(urlEqualTo(ISSUE + "/comment")).willReturn(okJson("{\"id\":\"70001\"}")));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    @Test
    void anOpenCommentIsAnsweredAndAskedAboutLast() {
        answered(comment());
        api.resetRequests();

        assertEquals("70001", source.reply(issue, REPLY));

        List<String> calls = api.getAllServeEvents().reversed().stream()
                .map(call -> call.getRequest().getMethod() + " " + call.getRequest().getUrl()).toList();
        assertEquals(List.of("GET " + ANSWERED, "POST " + ISSUE + "/comment"), calls.subList(calls.size() - 2, calls.size()), calls.toString());
    }

    @Test
    void aCommentThatWasRestrictedMeanwhileIsNotAnswered() {
        ObjectNode forARole = comment();
        forARole.putObject("visibility").put("type", "role").put("value", "TEST-few");
        for (ObjectNode closed : List.of(forARole, comment().put("jsdPublic", false), comment().put("id", "18"), mapper.createObjectNode())) {
            answered(closed);
            notWritten(REPLY);
        }
    }

    /** Deleted, or hidden from this account for good. */
    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 410})
    void aCommentThatCannotBeReadIsNotAnswered(int status) {
        api.stubFor(get(urlEqualTo(ANSWERED)).willReturn(aResponse().withStatus(status)));
        notWritten(REPLY);
    }

    @Test
    void aCommentWithoutAUsableIdIsNotAnswered() {
        for (String id : new String[]{null, "", "../17", "0"}) notWritten(new WorkSource.Reply(id, "TEST-text", "TEST-effect"));
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void aFaultThatMayPassIsTriedAgain(int status) {
        api.stubFor(get(urlEqualTo(ANSWERED)).willReturn(aResponse().withStatus(status)));

        WorkSourceException fault = assertThrows(WorkSourceException.class, () -> source.reply(issue, REPLY));

        assertTrue(fault.nothingWritten());
        assertFalse(fault.accessLost());
        api.verify(0, postRequestedFor(urlEqualTo(ISSUE + "/comment")));
        answered(comment());
        assertEquals("70001", source.reply(issue, REPLY));
    }

    @Test
    void aReplyThatIsThereAlreadyIsFoundAndNotWrittenAgain() {
        written(mapper.createObjectNode().put("id", "70000").put("body", WorkEffectMarker.body("TEST-text", "TEST-effect")));

        assertEquals("70000", source.reply(issue, REPLY));

        api.verify(0, postRequestedFor(urlEqualTo(ISSUE + "/comment")));
    }

    private void notWritten(WorkSource.Reply reply) {
        assertNull(source.reply(issue, reply));
        api.verify(0, postRequestedFor(urlEqualTo(ISSUE + "/comment")));
    }

    private ObjectNode comment() {
        return mapper.createObjectNode().put("id", "17").put("body", "/reject").put("jsdPublic", true);
    }

    private void answered(ObjectNode comment) {
        api.stubFor(get(urlEqualTo(ANSWERED)).willReturn(okJson(comment.toString())));
    }

    /** What the ticket's comment list holds. */
    private void written(ObjectNode... comments) {
        ObjectNode page = mapper.createObjectNode().put("startAt", 0).put("maxResults", 100).put("total", comments.length);
        page.set("comments", mapper.valueToTree(comments));
        api.stubFor(get(urlEqualTo(COMMENTS)).willReturn(okJson(page.toString())));
    }
}
