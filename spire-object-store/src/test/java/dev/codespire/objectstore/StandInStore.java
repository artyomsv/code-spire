package dev.codespire.objectstore;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

/** A stand-in for a store that does everything, until a test changes an answer. Its refusals hold a text that must not come out. */
abstract class StandInStore {

    static final String HIDDEN = "TEST-hidden";

    static final StoreKeys KEYS = new StoreKeys("TEST-ACCESS-KEY", "TEST-hidden-secret-key");

    static final String HOST = TestAddresses.ofThisMachine();

    WireMockServer server;

    WireMockServer elsewhere;

    @BeforeEach
    void start() {
        server = new WireMockServer(options().dynamicPort().dynamicHttpsPort());
        server.start();
        elsewhere = new WireMockServer(options().dynamicPort());
        elsewhere.start();
        elsewhere.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));
        everythingWorks();
    }

    @AfterEach
    void stop() {
        server.stop();
        elsewhere.stop();
    }

    private void everythingWorks() {
        server.stubFor(put(anyUrl()).willReturn(aResponse().withStatus(200)));
        server.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("spire-test")));
        server.stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
        server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(404)));
    }

    static ResponseDefinitionBuilder refusal(int status, String code) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/xml")
                .withBody("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>" + code + "</Code><Message>" + HIDDEN
                        + "</Message><RequestId>" + HIDDEN + "</RequestId></Error>");
    }

    String endpoint() {
        return "http://" + HOST + ":" + server.port();
    }

    static StoreConnection connection(String endpoint) {
        return new StoreConnection(new StoreLocation(endpoint, "", "test-bucket", "TEST", true), KEYS);
    }

    List<LoggedRequest> requests() {
        return server.findAll(anyRequestedFor(anyUrl()));
    }
}
