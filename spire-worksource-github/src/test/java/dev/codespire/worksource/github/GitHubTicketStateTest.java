package dev.codespire.worksource.github;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.worksource.WorkSource.Fetch;
import dev.codespire.worksource.WorkTicket;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

class GitHubTicketStateTest extends GitHubWorkSourceFixture {
    @Test
    void onlyExactIssueStatesAreKnown() {
        assertEquals(WorkTicket.State.OPEN, state(ticket()));
        assertEquals(WorkTicket.State.CLOSED, state(closed()));
        assertEquals(WorkTicket.State.UNKNOWN, state(ticket().put("state", "opened")));
        ObjectNode missing = ticket();
        missing.remove("state");
        assertEquals(WorkTicket.State.UNKNOWN, state(missing));
        missing.putArray("state").add("closed");
        assertEquals(WorkTicket.State.UNKNOWN, state(missing));
    }

    @Test
    void aFailedReadCannotConfirmClosureEvenWithAClosedBody() {
        String body = closed().toString();
        api.stubFor(get(urlEqualTo(path)).willReturn(okJson(body).withStatus(403)));
        assertInstanceOf(Fetch.Unavailable.class, source.fetch(issue));
        api.stubFor(get(urlEqualTo(path)).willReturn(okJson(body)));
        assertEquals(WorkTicket.State.CLOSED, assertInstanceOf(Fetch.Found.class, source.fetch(issue)).ticket().state());
    }

    @Test
    void requiresOneMatchingIssue() {
        ObjectNode pr = closed();
        pr.putObject("pull_request");
        unavailable(pr.toString());
        ObjectNode malformed = closed();
        malformed.putArray("labels").addObject().put("name", 42);
        unavailable(malformed.toString());
        unavailable(closed().put("id", 50002).toString());
        unavailable(closed().put("number", 43).toString());
        unavailable(closed().put("repository_url", api.baseUrl() + "/repos/TEST-other/repo").toString());
        unavailable("{\"state\":\"open\"," + closed().toString().substring(1));
        unavailable(closed() + " {}");
    }

    private ObjectNode closed() {
        return ticket().put("state", "closed");
    }

    private WorkTicket.State state(ObjectNode response) {
        api.stubFor(get(urlEqualTo(path)).willReturn(okJson(response.toString())));
        WorkTicket found = assertInstanceOf(Fetch.Found.class, source.fetch(issue)).ticket();
        assertEquals(response.path("state").asText(""), found.trackerStatus());
        return found.state();
    }

    private void unavailable(String response) {
        api.stubFor(get(urlEqualTo(path)).willReturn(okJson(response)));
        assertInstanceOf(Fetch.Unavailable.class, source.fetch(issue));
    }
}
