package dev.codespire.worksource.github;

import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkSourceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** The adapter's fixed reasons keep whether the forge refused access or only failed. */
class GitHubAccessLostTest extends GitHubWorkSourceFixture {
    @ParameterizedTest
    @CsvSource({"401,true", "403,true", "404,true", "410,false", "429,false", "503,false"})
    void everyReadSaysWhetherAccessIsLost(int status, boolean lost) {
        api.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(status)));
        api.stubFor(get(urlEqualTo(listing(1))).willReturn(aResponse().withStatus(status)));

        WorkSource.Fetch.Unavailable ticket = assertInstanceOf(WorkSource.Fetch.Unavailable.class, source.fetch(issue));
        assertEquals(lost, ticket.accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.listedIssues(null)).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.findComment(issue, "TEST-text", "TEST-effect")).accessLost());
        assertEquals(lost, assertThrows(WorkSourceException.class, () -> source.transitionApplied(issue, "closed", "TEST-effect")).accessLost());

        api.stubFor(get(urlEqualTo("/repos/" + scope)).willReturn(aResponse().withStatus(status)));
        assertEquals(lost, assertThrows(WorkSourceException.class,
                () -> new GitHubWorkSource(config(), mapper, "10001", scope)).accessLost());
    }

    @Test
    void aRateLimitIsNoLostAccess() {
        api.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(403).withHeader("Retry-After", "60")));

        assertFalse(source.fetch(issue).accessLost());
    }

    /** The ticket was read; that it is another one is no refusal. */
    @Test
    void anAnswerThatDoesNotFitIsNoLostAccess() {
        api.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("id", 50002).toString())));

        assertFalse(assertInstanceOf(WorkSource.Fetch.Unavailable.class, source.fetch(issue)).accessLost());
    }
}
