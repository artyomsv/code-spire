package dev.codespire.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.http.usage.ForgeApiCall;
import dev.codespire.http.usage.ForgeApiMeter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shared transport reports each request to its config's meter, and to nothing when the config has none. */
class PinnedTransportUsageTest {

    private static final String SOURCE = "context|localhost|TEST-provider";
    private static final HttpFailures FAILURES =
            (status, method, path, detail) -> new IllegalStateException("TEST-http-" + status);

    private WireMockServer api;
    private final List<ForgeApiCall> seen = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private PinnedJsonConfig plainConfig() {
        return new PinnedJsonConfig("TEST-API", api.baseUrl(), "Bearer TEST-token",
                Map.of("Accept", "application/json"), "TEST-capability required");
    }

    private PinnedJsonConfig meteredConfig() {
        return plainConfig().withMeter(new ForgeApiMeter(seen::add, SOURCE));
    }

    @Test
    void aReadIsReportedWithItsTemplate() {
        api.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/issues/9")).willReturn(okJson("{\"number\":9}")));

        new PinnedJsonClient(meteredConfig(), new ObjectMapper(), FAILURES)
                .getJson("/repos/TEST-owner/TEST-repo/issues/9");

        assertEquals(1, seen.size());
        assertEquals(SOURCE, seen.getFirst().source());
        assertEquals("/repos/{}/{}/issues/{}", seen.getFirst().pathTemplate());
        assertEquals(200, seen.getFirst().status());
    }

    @Test
    void aWriteIsReported() {
        api.stubFor(post(urlEqualTo("/repos/TEST-owner/TEST-repo/issues/9/comments")).willReturn(okJson("{\"id\":1}")));

        new PinnedJsonWriter(meteredConfig(), new ObjectMapper(), FAILURES)
                .post("/repos/TEST-owner/TEST-repo/issues/9/comments", "{\"body\":\"TEST\"}");

        assertEquals("POST", seen.getFirst().method());
    }

    @Test
    void aRefusedReadIsReportedAsLimitedAndStillFails() {
        api.stubFor(get(urlEqualTo("/user")).willReturn(aResponse().withStatus(429).withBody("{}")));

        assertThrows(IllegalStateException.class,
                () -> new PinnedJsonClient(meteredConfig(), new ObjectMapper(), FAILURES).getJson("/user"));

        assertTrue(seen.getFirst().limited());
    }

    @Test
    void aRedirectHopToAnotherOriginIsNotCounted() {
        WireMockServer storage = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        storage.start();
        try {
            // Another port is another origin: the token is not sent there, and the forge does not count the hop.
            storage.stubFor(get(urlEqualTo("/TEST-blob")).willReturn(okJson("{\"ok\":true}")));
            api.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/issues/9")).willReturn(aResponse().withStatus(302)
                    .withHeader("Location", "http://localhost:" + storage.port() + "/TEST-blob")));

            new PinnedJsonClient(meteredConfig(), new ObjectMapper(), FAILURES)
                    .getJson("/repos/TEST-owner/TEST-repo/issues/9");

            assertEquals(1, seen.size());
            assertEquals(302, seen.getFirst().status());
        } finally {
            storage.stop();
        }
    }

    @Test
    void aRequestWithNoResponseIsReportedAndStillFails() {
        PinnedJsonClient client = new PinnedJsonClient(meteredConfig(), new ObjectMapper(), FAILURES);
        api.stop();

        assertThrows(java.io.UncheckedIOException.class, () -> client.getJson("/user"));

        assertEquals(1, seen.size());
        assertEquals(0, seen.getFirst().status());
    }

    @Test
    void aConfigWithNoMeterCountsNothingAndStillWorks() {
        api.stubFor(get(urlEqualTo("/user")).willReturn(okJson("{\"login\":\"TEST\"}")));

        assertEquals("TEST", new PinnedJsonClient(plainConfig(), new ObjectMapper(), FAILURES)
                .getJson("/user").path("login").asText());
        assertTrue(seen.isEmpty());
        assertSame(ForgeApiMeter.NONE, plainConfig().meter());
    }

    @Test
    void aNullMeterIsTheNoneMeter() {
        assertSame(ForgeApiMeter.NONE, plainConfig().withMeter(null).meter());
    }
}
