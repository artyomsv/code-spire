package dev.codespire.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Only the API's own refusal of access is marked as one. */
class AccessLostTest {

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
    @ValueSource(ints = {401, 403, 404})
    void aRefusalIsMarked(int status) {
        RuntimeException failure = failureOf(aResponse().withStatus(status));

        assertEquals(status == 404, AccessLost.ticketRefusalStatus(failure).isPresent());
        assertTrue(AccessLost.causedBy(failure));
        assertTrue(AccessLost.ofTickets(failure));
    }

    /** What a 410 says depends on what was read, which only the caller knows. */
    @Test
    void goneIsARefusalOfTicketsAlone() {
        RuntimeException failure = failureOf(aResponse().withStatus(410));

        assertEquals(410, AccessLost.ticketRefusalStatus(failure).orElseThrow());
        assertFalse(AccessLost.causedBy(failure));
        assertTrue(AccessLost.ofTickets(failure));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 429, 500, 502, 503})
    void anotherFailureIsNot(int status) {
        RuntimeException failure = failureOf(aResponse().withStatus(status));

        assertFalse(AccessLost.causedBy(failure));
        assertFalse(AccessLost.ofTickets(failure));
        assertTrue(AccessLost.ticketRefusalStatus(failure).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 410})
    void redirectTargetCannotSupplyTheTicketStatus(int status) {
        api.stubFor(get(urlEqualTo("/TEST-other")).willReturn(aResponse().withStatus(status)));
        RuntimeException failure = failureOf(aResponse().withStatus(302).withHeader("Location", "/TEST-other"));

        assertTrue(AccessLost.ofTickets(failure));
        assertTrue(AccessLost.ticketRefusalStatus(failure).isEmpty());
    }

    @Test
    void neitherMessageNorWrappedFailureSuppliesTheStatus() {
        RuntimeException failure = failureOf(aResponse().withStatus(404));
        assertTrue(AccessLost.ticketRefusalStatus(new IllegalStateException("HTTP 410", failure)).isEmpty());
    }

    /** GitHub answers a rate limit with 403. */
    @Test
    void aRateLimitThatLooksLikeARefusalIsNot() {
        RuntimeException limited = failureOf(aResponse().withStatus(403).withHeader("Retry-After", "60"));
        assertFalse(AccessLost.causedBy(limited));
        assertTrue(AccessLost.ticketRefusalStatus(limited).isEmpty());
        assertTrue(HttpRateLimit.until(limited).isPresent());
        assertFalse(AccessLost.causedBy(failureOf(aResponse().withStatus(403).withHeader("x-ratelimit-remaining", "0"))));
        assertFalse(AccessLost.causedBy(failureOf(aResponse().withStatus(403).withBody("You have exceeded a secondary rate limit"))));
    }

    @Test
    void aCallWithNoAnswerIsNot() {
        assertFalse(AccessLost.causedBy(failureOf(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))));
    }

    private RuntimeException failureOf(ResponseDefinitionBuilder answer) {
        api.stubFor(get(urlEqualTo("/TEST-path")).willReturn(answer));
        PinnedJsonConfig config = new PinnedJsonConfig("TEST-API", api.baseUrl(), "Bearer TEST-token", Map.of(), "TEST-hint");
        PinnedJsonClient client = new PinnedJsonClient(config, new ObjectMapper(),
                (status, method, path, detail) -> new IllegalStateException("TEST-http-" + status));
        return assertThrows(RuntimeException.class, () -> client.getIdentityResponse("/TEST-path"));
    }
}
