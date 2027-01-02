package dev.codespire.worksource.github;

import dev.codespire.worksource.TicketRefusalContract;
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
        new TicketRefusalContract(source, issue,
                response -> api.stubFor(get(urlPathEqualTo(path)).willReturn(response))).verify();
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
