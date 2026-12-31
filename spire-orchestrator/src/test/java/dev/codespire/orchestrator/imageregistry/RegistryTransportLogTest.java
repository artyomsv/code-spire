package dev.codespire.orchestrator.imageregistry;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.quarkus.test.junit.QuarkusTest;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What Apache HttpClient, the client of an image registry, writes to the log of this service. The call is made with the
 * library itself: the image store takes only a server with a public certificate.
 */
@QuarkusTest
class RegistryTransportLogTest extends ImageRegistryFixture {

    private static final String BASIC = Base64.getEncoder()
            .encodeToString(("TEST-robot:" + SECRET).getBytes(StandardCharsets.UTF_8));

    private static final String TOKEN = "TEST-token-in-an-answer";

    private static final String HEADERS = "org.apache.hc.client5.http.headers";

    /** Held here, because the level of a logger that nobody holds can be lost. */
    private final Logger parent = Logger.getLogger("org.apache.hc.client5");

    private final Logger headers = Logger.getLogger(HEADERS);

    private Level parentBefore;

    private Level headersBefore;

    private WireMockServer server;

    @BeforeEach
    void anOperatorLooksAtTheClient() {
        parentBefore = parent.getLevel();
        headersBefore = headers.getLevel();
        parent.setLevel(Level.ALL);
        server = new WireMockServer(options().dynamicPort());
        server.start();
        server.stubFor(get(urlEqualTo("/token")).withHeader("Authorization", equalTo("Basic " + BASIC))
                .willReturn(aResponse().withStatus(200).withBody("{\"token\":\"" + TOKEN + "\"}")));
    }

    @AfterEach
    void putTheLevelsBack() {
        parent.setLevel(parentBefore);
        headers.setLevel(headersBefore);
        server.stop();
    }

    @Test
    void theLowestLevelOfAParentPrintsNoLogin() throws IOException {
        callWithALogin();

        assertTrue(logged().stream().anyMatch(line -> line.contains("/token")), "the client logs, but not to this test");
        assertFalse(isLogged(BASIC), "the login is in the log");
        assertFalse(isLogged(SECRET), "the secret is in the log");
        assertFalse(isLogged(TOKEN), "the token of the answer is in the log");
    }

    /** Shows that the test above looks in the right place. */
    @Test
    void theExactNameTurnsItOnOnPurpose() throws IOException {
        headers.setLevel(Level.ALL);

        callWithALogin();

        assertTrue(isLogged(BASIC), "the headers are printed by another category now");
    }

    /** The names that httpclient5 5.6.4 gives to its loggers of headers and bytes. The last two are for HTTP/2. */
    @ParameterizedTest
    @ValueSource(strings = {HEADERS, "org.apache.hc.client5.http.wire", "org.apache.hc.client5.http2.frame",
            "org.apache.hc.client5.http2.frame.payload"})
    void eachCategoryThatPrintsHeadersOrBytesIsOff(String category) {
        assertFalse(Logger.getLogger(category).isLoggable(Level.SEVERE), category);
    }

    private boolean isLogged(String text) {
        return logged().stream().anyMatch(line -> line.contains(text));
    }

    private void callWithALogin() throws IOException {
        HttpGet request = new HttpGet("http://localhost:" + server.port() + "/token");
        request.setHeader("Authorization", "Basic " + BASIC);
        // An answer that is compressed would be unreadable in the log, and the test would pass for that reason.
        try (CloseableHttpClient client = HttpClients.custom().disableContentCompression().build()) {
            String answer = client.execute(request, response -> EntityUtils.toString(response.getEntity()));
            assertEquals("{\"token\":\"" + TOKEN + "\"}", answer);
        }
    }
}
