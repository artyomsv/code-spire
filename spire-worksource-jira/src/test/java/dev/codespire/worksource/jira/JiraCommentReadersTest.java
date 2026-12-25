package dev.codespire.worksource.jira;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.jira.JiraConfig;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSourceActivity;
import dev.codespire.worksource.WorkSourceType;
import java.net.URI;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A comment that only some readers of the issue can read must say so, or its reply tells the others about it. */
class JiraCommentReadersTest {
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
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    @Test
    void anOrdinaryCommentIsReadByEveryone() {
        assertTrue(read(comment()).unrestricted());
        assertTrue(read(comment().putNull("visibility")).unrestricted());
        assertTrue(read(comment().put("jsdPublic", true)).unrestricted());
    }

    @Test
    void aCommentForARoleOrAGroupIsRestrictedAndKeepsItsCommand() {
        for (String type : new String[]{"role", "group"}) {
            ObjectNode comment = comment().put("jsdPublic", true);
            comment.putObject("visibility").put("type", type).put("value", "TEST-few");
            assertRestricted(comment);
        }
    }

    @Test
    void anInternalCommentOfAServiceProjectIsRestricted() {
        assertRestricted(comment().put("jsdPublic", false));
    }

    @Test
    void readersThatCannotBeUnderstoodAreRestricted() {
        assertRestricted(comment().put("visibility", "TEST-unknown"));
        assertRestricted(comment().put("jsdPublic", "TEST-unknown"));
    }

    private void assertRestricted(ObjectNode comment) {
        WorkSourceActivity activity = read(comment);
        assertFalse(activity.unrestricted(), comment.toString());
        assertEquals("900123", activity.actorId());
        assertEquals(new WorkSourceActivity.Command("reject", true), activity.command());
    }

    private ObjectNode comment() {
        ObjectNode comment = mapper.createObjectNode().put("id", "17").put("created", "2026-09-14T12:00:00.000+0000").put("body", "/reject");
        comment.putObject("author").put("accountId", "900123");
        return comment;
    }

    private WorkSourceActivity read(ObjectNode comment) {
        ObjectNode page = mapper.createObjectNode().put("startAt", 0).put("maxResults", 100).put("total", 1);
        page.putArray("comments").add(comment);
        api.stubFor(get(urlEqualTo("/rest/api/2/issue/50001/comment?startAt=0&maxResults=100&orderBy=created"))
                .willReturn(okJson(page.toString())));
        return source.activities(issue, null).items().getFirst();
    }
}
