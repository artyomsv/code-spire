package dev.codespire.worksource.github;

import dev.codespire.worksource.WorkSource.Fetch;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkSourceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** The adapter's fixed reasons keep whether the forge refused access or only failed. */
class GitHubAccessLostTest extends GitHubWorkSourceFixture {
    @Test
    void onlyDirectTicketRefusalsIdentifyMissingOrGoneTickets() {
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
        api.stubFor(get(urlPathEqualTo(path)).willReturn(aResponse()
                .withStatus(answer.status()).withHeader("Content-Type", "application/json")
                .withBody("{\"message\":\"TEST-private HTTP 404 or 410\"}")));

        Fetch.Unavailable result = assertInstanceOf(Fetch.Unavailable.class, source.fetch(issue));
        assertEquals(answer.expected(), result.refusal());
        assertEquals(answer.expected() != Fetch.Refusal.NONE, result.accessLost());
        assertNull(result.retryAt());
        assertFalse(result.reason().contains("TEST-private"));
    }

    private void assertLimited(WorkSource source, WorkIssueLocation issue, int status) {
        api.stubFor(get(urlPathEqualTo(path)).willReturn(aResponse()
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
        api.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(status)));
        api.stubFor(get(urlEqualTo(path + "/timeline?per_page=100&page=1")).willReturn(aResponse().withStatus(status)));
        api.stubFor(get(urlEqualTo(listing(1))).willReturn(aResponse().withStatus(status)));

        WorkSource.Fetch.Unavailable ticket = assertInstanceOf(WorkSource.Fetch.Unavailable.class, source.fetch(issue));
        assertEquals(lost, ticket.accessLost());
        assertEquals(lostElsewhere, assertThrows(WorkSourceException.class, () -> source.labelEvents(issue, null)).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.listedIssues(null)).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.resolve("42")).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.findComment(issue, "TEST-text", "TEST-effect")).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.transitionApplied(issue, "closed", "TEST-effect")).accessLost());

        api.stubFor(get(urlEqualTo("/repos/" + scope)).willReturn(aResponse().withStatus(status)));
        assertEquals(lostElsewhere, assertThrows(WorkSourceException.class,
                () -> new GitHubWorkSource(config(), mapper, "10001", scope)).accessLost());
    }

    /** The ticket answers, so a 410 of its comments does not say that the ticket is refused. */
    @Test
    void goneCommentsAreNoLostAccess() {
        api.stubFor(get(urlEqualTo(path + "/comments?per_page=100&page=1")).willReturn(aResponse().withStatus(410)));

        assertFalse(assertThrows(WorkSourceException.class, () -> source.findComment(issue, "TEST-text", "TEST-effect")).accessLost());
    }

    /** The ticket was read; that it is another one is no refusal. */
    @Test
    void anAnswerThatDoesNotFitIsNoLostAccess() {
        api.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("id", 50002).toString())));

        assertFalse(assertInstanceOf(WorkSource.Fetch.Unavailable.class, source.fetch(issue)).accessLost());
    }
}
