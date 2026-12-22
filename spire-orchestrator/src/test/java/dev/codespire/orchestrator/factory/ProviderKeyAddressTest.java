package dev.codespire.orchestrator.factory;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A secret goes only to the address the operator saw. Another session moves the provider while the form is open; the
 * other host would accept any key, so only a refusal before the call keeps the secret from it.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ProviderKeyAddressTest extends ProviderKeyResourceFixture {

    private WireMockServer otherHost;

    @BeforeEach
    void anotherHostThatAcceptsAnyKey() {
        otherHost = new WireMockServer(options().dynamicPort());
        otherHost.start();
        otherHost.stubFor(get(urlEqualTo("/models"))
                .willReturn(okJson("{\"data\":[]}")));
    }

    @AfterEach
    void stopTheOtherHost() {
        otherHost.stop();
    }

    @Test
    void anAddedKeyIsNotSentToAnAddressTheOperatorDidNotSee() throws SQLException {
        moveToTheOtherHost();

        answered(given().contentType("application/json").body(input(SECRET))
                .when().post(path()).then().statusCode(409)).body(containsString("Reload"));

        nobodyWasAsked();
        given().when().get(path()).then().statusCode(200).body("$", hasSize(0));
    }

    @Test
    void aReplacedKeyIsNotSentToAnAddressTheOperatorDidNotSee() throws SQLException {
        String id = added();
        String ciphertext = column(id, "api_key");
        moveToTheOtherHost();

        answered(given().contentType("application/json").body(input(NEW_SECRET))
                .when().put(path() + "/" + id).then().statusCode(409)).body(containsString("Reload"));

        nobodyWasAsked();
        assertEquals(ciphertext, column(id, "api_key"), "the old secret stays");
    }

    @Test
    void aSecretWithoutAnAddressIsRefused() {
        String id = added();
        vendor.resetRequests();
        for (String missing : new String[] {null, " "}) {
            answered(given().contentType("application/json").body(inputAt(missing, NEW_SECRET))
                    .when().post(path()).then().statusCode(400)).body(containsString("baseUrl"));
            answered(given().contentType("application/json").body(inputAt(missing, NEW_SECRET))
                    .when().put(path() + "/" + id).then().statusCode(400)).body(containsString("baseUrl"));
        }

        nobodyWasAsked();
    }

    /** With no secret nothing is sent anywhere, so the address does not matter. */
    @Test
    void aNewLabelAndBudgetNeedNoAddress() throws SQLException {
        String id = added();
        moveToTheOtherHost();
        Map<String, Object> settings = input(null);
        settings.remove("baseUrl");
        settings.put("label", label + "-renamed");
        settings.put("budgetMillicents", 500_000);

        given().contentType("application/json").body(settings).when().put(path() + "/" + id)
                .then().statusCode(200)
                .body("label", is(label + "-renamed"))
                .body("budget.limitMillicents", is(500_000));

        nobodyWasAsked();
    }

    /** The way on after the refusal: the operator reloads, sees the new address and accepts it. */
    @Test
    void aKeyForTheAddressTheOperatorSeesNowIsTestedThere() throws SQLException {
        moveToTheOtherHost();

        given().contentType("application/json").body(inputAt(otherHost.baseUrl(), SECRET))
                .when().post(path()).then().statusCode(201);

        otherHost.verify(getRequestedFor(urlEqualTo("/models"))
                .withHeader("Authorization", equalTo("Bearer " + SECRET)));
        vendor.verify(0, anyRequestedFor(anyUrl()));
    }

    private void moveToTheOtherHost() throws SQLException {
        vendor.resetRequests();
        sql("UPDATE llm_provider SET base_url = ? WHERE id = ?", otherHost.baseUrl(), provider);
    }

    private void nobodyWasAsked() {
        otherHost.verify(0, anyRequestedFor(anyUrl()));
        vendor.verify(0, anyRequestedFor(anyUrl()));
    }
}
