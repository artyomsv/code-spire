package dev.codespire.worksource;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import dev.codespire.worksource.WorkSource.Fetch;
import java.util.function.Consumer;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static org.junit.jupiter.api.Assertions.*;

/** Each adapter supplies the endpoint for the direct ticket read, including its own path encoding. */
public record TicketRefusalContract(WorkSource source, WorkIssueLocation issue, Consumer<ResponseDefinitionBuilder> respond) {
    public void verify() {
        assertRead(404, Fetch.Refusal.NOT_FOUND);
        assertRead(410, Fetch.Refusal.GONE);
        assertRead(401, Fetch.Refusal.ACCESS_DENIED);
        assertRead(403, Fetch.Refusal.ACCESS_DENIED);
        assertRead(503, Fetch.Refusal.NONE);
        assertRead(200, Fetch.Refusal.NONE);
        assertLimited(403);
        assertLimited(429);
    }

    private void assertRead(int status, Fetch.Refusal expected) {
        respond.accept(aResponse().withStatus(status).withHeader("Content-Type", "application/json")
                .withBody("{\"message\":\"TEST-private HTTP 404 or 410\"}"));
        Fetch.Unavailable result = assertInstanceOf(Fetch.Unavailable.class, source.fetch(issue));
        assertEquals(expected, result.refusal());
        assertEquals(expected != Fetch.Refusal.NONE, result.accessLost());
        assertNull(result.retryAt());
        assertFalse(result.reason().contains("TEST-private"));
    }

    private void assertLimited(int status) {
        respond.accept(aResponse().withStatus(status).withHeader("Retry-After", "120"));
        Fetch.Unavailable result = assertInstanceOf(Fetch.Unavailable.class, source.fetch(issue));
        assertEquals(Fetch.Refusal.NONE, result.refusal());
        assertFalse(result.accessLost());
        assertNotNull(result.retryAt());
    }
}
