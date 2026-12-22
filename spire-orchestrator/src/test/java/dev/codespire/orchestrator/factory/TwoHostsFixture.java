package dev.codespire.orchestrator.factory;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.util.HashMap;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.RestAssured.given;

/** The provider's vendor, and another host its provider moves to, which accepts any key until a test says otherwise. */
abstract class TwoHostsFixture extends ProviderKeyResourceFixture {

    WireMockServer otherHost;

    @BeforeEach
    void anotherHostThatAcceptsAnyKey() {
        otherHost = new WireMockServer(options().dynamicPort());
        otherHost.start();
        otherHostAnswers(200);
    }

    @AfterEach
    void stopTheOtherHost() {
        otherHost.stop();
    }

    void otherHostAnswers(int status) {
        otherHost.stubFor(get(urlEqualTo("/models")).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody("{\"data\":[]}")));
    }

    /** The vendor's requests so far are forgotten: they are the setup's own. */
    void moveToTheOtherHost() {
        vendor.resetRequests();
        TestPoolKeys.moveTo(provider, otherHost.baseUrl());
    }

    void nobodyWasAsked() {
        otherHost.verify(0, anyRequestedFor(anyUrl()));
        vendor.verify(0, anyRequestedFor(anyUrl()));
    }

    /** Presses Check on a card that shows {@code shown} and the key's secret of now; null sends no address. */
    ValidatableResponse checkAt(String shown, String keyId) {
        return checkAt(shown, keyId, shownVersion(keyId));
    }

    /** The same on a card that shows this version; null sends none. */
    ValidatableResponse checkAt(String shown, String keyId, Integer version) {
        Map<String, Object> body = new HashMap<>();
        body.put("baseUrl", shown);
        body.put("secretVersion", version);
        return answered(given().contentType("application/json").body(body)
                .when().post(path() + "/" + keyId + "/check").then());
    }
}
