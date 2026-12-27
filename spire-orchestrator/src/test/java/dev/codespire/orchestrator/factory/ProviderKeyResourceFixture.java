package dev.codespire.orchestrator.factory;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** One provider at a stand-in vendor, and its keys over the API, for the tests of {@link ProviderKeyResource}. */
abstract class ProviderKeyResourceFixture {

    static final String SECRET = "TEST-secret-never-returned";
    static final String NEW_SECRET = "TEST-new-secret-never-returned";

    @Inject
    HarnessCredentialPool pool;

    @Inject
    ProviderKeys keys;

    @Inject
    DataSource dataSource;

    WireMockServer vendor;
    UUID provider;
    String label;

    @BeforeEach
    void aProviderAtTheStandIn() throws SQLException {
        vendor = new WireMockServer(options().dynamicPort());
        vendor.start();
        vendorAnswers(200);
        provider = aProvider();
        label = "TEST-provider-key-" + UUID.randomUUID();
    }

    @AfterEach
    void removeOurs() throws SQLException {
        vendor.stop();
        sql("DELETE FROM harness_credential WHERE provider_id IN (SELECT id FROM llm_provider WHERE name = 'TEST-keys')");
        sql("DELETE FROM llm_provider WHERE name = 'TEST-keys'");
    }

    String path() {
        return "/api/llm-providers/" + provider + "/keys";
    }

    /** What the form sends while the provider is still at the stand-in vendor. */
    Map<String, Object> input(String apiKey) {
        return inputAt(vendor.baseUrl(), apiKey);
    }

    Map<String, Object> inputAt(String baseUrl, String apiKey) {
        Map<String, Object> input = new HashMap<>();
        input.put("baseUrl", baseUrl);
        input.put("label", label);
        input.put("apiKey", apiKey);
        return input;
    }

    /** The version of a key's secret, as a card that is read now shows it. */
    int shownVersion(String keyId) {
        return given().when().get(path()).then().statusCode(200)
                .extract().path("find { it.id == '" + keyId + "' }.secretVersion");
    }

    String added() {
        return given().contentType("application/json").body(input(SECRET))
                .when().post(path()).then().statusCode(201).extract().path("id");
    }

    /** No answer of this API, a refusal included, holds a secret. */
    static ValidatableResponse answered(ValidatableResponse response) {
        return response.body(not(containsString("never-returned")));
    }

    void vendorAnswers(int status) {
        vendor.stubFor(get(urlEqualTo("/models")).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody("{\"data\":[]}")));
    }

    HarnessCredentialPool.PoolMember picked() {
        return assertInstanceOf(Selection.Chosen.class, pool.selectForProvider(provider)).member();
    }

    UUID aProvider() throws SQLException {
        UUID id = UUID.randomUUID();
        sql("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                + " VALUES (?, 'TEST-keys', 'openai', ?, TRUE, FALSE)", id, vendor.baseUrl());
        return id;
    }

    String column(String id, String name) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT CAST(" + name + " AS text) FROM harness_credential WHERE id = ?")) {
            ps.setObject(1, UUID.fromString(id));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    void sql(String statement, Object... params) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }
}
