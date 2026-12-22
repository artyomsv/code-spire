package dev.codespire.orchestrator.factory;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.sun.net.httpserver.HttpServer;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The keys of one provider, over the API and against a stand-in vendor: a new secret is tried before it is stored, a
 * changed key keeps its id, and only the vendor's own refusal takes a key out of use.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ProviderKeyResourceTest {

    private static final String SECRET = "TEST-secret-never-returned";
    private static final String NEW_SECRET = "TEST-new-secret-never-returned";
    private static final String ELSEWHERE = "https://moved.example.invalid";

    @Inject
    HarnessCredentialPool pool;

    @Inject
    ProviderKeys keys;

    @Inject
    DataSource dataSource;

    private WireMockServer vendor;
    private UUID provider;
    private String label;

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

    @Test
    void anAddedKeyIsTriedStoredAndNeverReturned() {
        String id = answered(given().contentType("application/json").body(input(SECRET))
                .when().post(path()).then().statusCode(201))
                .body("providerId", is(provider.toString()))
                .body("label", is(label))
                .body("enabled", is(true))
                .body("keyChangedAt", nullValue())
                .extract().path("id");

        vendor.verify(getRequestedFor(urlEqualTo("/models")).withHeader("Authorization", equalTo("Bearer " + SECRET)));
        answered(given().when().get(path()).then().statusCode(200)).body("$", hasSize(1)).body("[0].id", is(id));
        assertEquals(SECRET, picked().apiKey());
    }

    @Test
    void aKeyTheVendorRefusesIsNotAdded() {
        vendorAnswers(401);

        answered(given().contentType("application/json").body(input(SECRET)).when().post(path()).then().statusCode(400));

        given().when().get(path()).then().statusCode(200).body("$", hasSize(0));
    }

    @Test
    void anAddNeedsAKeyALabelAndAKnownProvider() {
        given().contentType("application/json").body(input(null)).when().post(path())
                .then().statusCode(400).body(containsString("apiKey"));
        Map<String, Object> noLabel = input(SECRET);
        noLabel.put("label", " ");
        given().contentType("application/json").body(noLabel).when().post(path())
                .then().statusCode(400).body(containsString("label"));
        Map<String, Object> longLabel = input(SECRET);
        longLabel.put("label", "x".repeat(129));
        given().contentType("application/json").body(longLabel).when().post(path()).then().statusCode(400);
        String unknown = "/api/llm-providers/" + UUID.randomUUID() + "/keys";
        given().contentType("application/json").body(input(SECRET)).when().post(unknown).then().statusCode(404);
        given().when().get(unknown).then().statusCode(404);
        given().when().get("/api/llm-providers/TEST-not-an-id/keys").then().statusCode(400);
        assertEquals(0, vendor.getAllServeEvents().size(), "a refused request sends no key to the vendor");
    }

    @Test
    void aTakenLabelIsAConflict() {
        added();

        given().contentType("application/json").body(input(NEW_SECRET)).when().post(path())
                .then().statusCode(409).body(containsString(label));

        UUID other = TestPoolKeys.addTo(provider, "TEST-other-" + UUID.randomUUID(), SECRET);
        given().contentType("application/json").body(input(null)).when().put(path() + "/" + other)
                .then().statusCode(409).body(containsString(label));
    }

    /** The provider can go between the vendor's answer and the write. The store answers that, not a foreign key. */
    @Test
    void aKeyForAProviderThatIsGoneIsNotFound() throws SQLException {
        UUID gone = aProvider();
        sql("DELETE FROM llm_provider WHERE id = ?", gone);

        assertEquals(Optional.empty(), keys.add(new ProviderKeys.TestedAt(gone, vendor.baseUrl()),
                new ProviderKeys.KeyInput(label, SECRET, null, null)));
    }

    /** Settings alone say nothing about the secret, so nothing is sent and an earlier refusal stands. */
    @Test
    void aBlankKeyKeepsTheSecretAndTheRefusal() throws SQLException {
        String id = added();
        sql("UPDATE harness_credential SET rejected_at = now() WHERE id = ?", UUID.fromString(id));
        String stored = column(id, "api_key");
        vendor.resetRequests();
        Map<String, Object> settings = input("  ");
        settings.put("label", label + "-renamed");
        settings.put("budgetMillicents", 500_000);
        settings.put("budgetResetDay", 31);

        answered(given().contentType("application/json").body(settings)
                .when().put(path() + "/" + id).then().statusCode(200))
                .body("id", is(id))
                .body("label", is(label + "-renamed"))
                .body("rejectedAt", notNullValue())
                .body("keyChangedAt", nullValue())
                .body("budget.limitMillicents", is(500_000))
                .body("budget.resetDay", is(31));

        assertEquals(stored, column(id, "api_key"));
        assertEquals(0, vendor.getAllServeEvents().size(), "the vendor is asked only about a new secret");
    }

    @Test
    void aNewKeyTheVendorRefusesChangesNothing() throws SQLException {
        String id = added();
        String stored = column(id, "api_key");
        vendorAnswers(401);
        Map<String, Object> change = input(NEW_SECRET);
        change.put("label", label + "-renamed");

        answered(given().contentType("application/json").body(change)
                .when().put(path() + "/" + id).then().statusCode(400));

        assertEquals(stored, column(id, "api_key"));
        assertEquals(label, column(id, "label"), "no other field is saved either");
        vendor.verify(getRequestedFor(urlEqualTo("/models"))
                .withHeader("Authorization", equalTo("Bearer " + NEW_SECRET)));
    }

    /** Every state the old secret earned goes with it: without a cleared exhausted_at the key would be picked last. */
    @Test
    void aNewKeyKeepsTheIdAndIsPickedNext() throws SQLException {
        String id = added();
        for (String earned : new String[] {"rejected_at = now(), rate_limited_until = NULL",
                "rejected_at = NULL, rate_limited_until = now() + interval '1 hour'"}) {
            sql("UPDATE harness_credential SET key_changed_at = NULL, exhausted_at = now(), " + earned + " WHERE id = ?",
                    UUID.fromString(id));
            assertFalse(pool.selectForProvider(provider) instanceof Selection.Chosen, earned);

            answered(given().contentType("application/json").body(input(NEW_SECRET))
                    .when().put(path() + "/" + id).then().statusCode(200))
                    .body("id", is(id))
                    .body("rejectedAt", nullValue())
                    .body("rateLimitedUntil", nullValue())
                    .body("keyChangedAt", notNullValue());

            assertEquals(NEW_SECRET, picked().apiKey(), earned);
            assertNull(column(id, "exhausted_at"), earned);
        }
    }

    @Test
    void aBudgetIsPositiveAndItsResetDayIsADayOfAMonth() {
        String id = added();
        refusesValue(id, "budgetMillicents", 0);
        refusesValue(id, "budgetMillicents", -1);
        refusesValue(id, "budgetMillicents", ProviderKeyResource.MAX_BUDGET_MILLICENTS + 1);
        refusesValue(id, "budgetResetDay", 0);
        refusesValue(id, "budgetResetDay", 32);
    }

    /** The page reads a budget as a JavaScript number, so one it cannot read exactly is not stored. */
    @Test
    void theLargestBudgetAPageCanReadIsStored() throws SQLException {
        String id = added();
        Map<String, Object> change = input(null);
        change.put("budgetMillicents", ProviderKeyResource.MAX_BUDGET_MILLICENTS);

        given().contentType("application/json").body(change).when().put(path() + "/" + id).then().statusCode(200);

        assertEquals("9007199254740991", column(id, "budget_millicents"));
    }

    private void refusesValue(String id, String field, long value) {
        Map<String, Object> change = input(null);
        change.put(field, value);
        given().contentType("application/json").body(change).when().put(path() + "/" + id)
                .then().statusCode(400).body(containsString(field));
        change.put("apiKey", SECRET);
        change.put("label", label + "-second");
        given().contentType("application/json").body(change).when().post(path())
                .then().statusCode(400).body(containsString(field));
    }

    @Test
    void aKeyUnderAnotherProviderIsNotFound() throws SQLException {
        String id = added();
        String elsewhere = "/api/llm-providers/" + aProvider() + "/keys/" + id;
        vendor.resetRequests();

        given().contentType("application/json").body(input(NEW_SECRET)).when().put(elsewhere).then().statusCode(404);
        given().when().post(elsewhere + "/check").then().statusCode(404);

        assertEquals(0, vendor.getAllServeEvents().size(), "a secret is not sent for a key that is not there");
    }

    /** 401 and 403 are both a refusal here, and a passing check takes it back. */
    @Test
    void aCheckTheVendorRefusesMarksTheKeyAndAPassingOneClearsIt() throws SQLException {
        String id = added();
        for (int refusal : new int[] {401, 403}) {
            vendorAnswers(refusal);
            answered(check(id)).body("ok", is(false)).body("detail", notNullValue());
            assertNotNull(column(id, "rejected_at"), "status " + refusal);

            vendorAnswers(200);
            answered(check(id)).body("ok", is(true)).body("detail", nullValue());
            assertNull(column(id, "rejected_at"), "status " + refusal);
        }
    }

    /** The vendor answers, so the rest is over. The secret is the same, so a late refusal of a run still counts. */
    @Test
    void aPassingCheckEndsARest() throws SQLException {
        String id = added();
        TestPoolKeys.markRateLimited(UUID.fromString(id), Instant.now().plus(1, ChronoUnit.HOURS));
        assertFalse(pool.selectForProvider(provider) instanceof Selection.Chosen, "the key rests");

        check(id).body("ok", is(true));

        assertNull(column(id, "rate_limited_until"));
        assertNull(column(id, "key_changed_at"));
        assertEquals(UUID.fromString(id), picked().id());
    }

    /** An outage or an unexpected status says nothing about the key, whichever state it is in. */
    @Test
    void anInconclusiveCheckChangesNothing() throws SQLException {
        String id = added();
        vendorAnswers(500);
        check(id).body("ok", is(false));
        assertNull(column(id, "rejected_at"));

        sql("UPDATE harness_credential SET rejected_at = now() WHERE id = ?", UUID.fromString(id));
        String refusedAt = column(id, "rejected_at");
        vendor.stop();
        check(id).body("ok", is(false)).body("detail", notNullValue());
        assertEquals(refusedAt, column(id, "rejected_at"));
    }

    /** An answer about the old secret can arrive after a new one is stored, and it says nothing about the new one. */
    @Test
    void anAnswerAboutAReplacedSecretIsNotRecorded() throws SQLException {
        String id = added();
        ProviderKeys.StoredKey checked = keys.stored(provider, UUID.fromString(id)).orElseThrow();
        given().contentType("application/json").body(input(NEW_SECRET)).when().put(path() + "/" + id)
                .then().statusCode(200);

        assertFalse(keys.recordRefused(checked));

        assertNull(column(id, "rejected_at"));
    }

    /** The provider got another address while the vendor answered: a refusal there says nothing about the new one. */
    @Test
    void anAnswerFromAnOldAddressIsNotRecorded() throws SQLException {
        String id = added();
        ProviderKeys.StoredKey checked = keys.stored(provider, UUID.fromString(id)).orElseThrow();
        moveTheProvider();

        assertFalse(keys.recordRefused(checked));
        assertNull(column(id, "rejected_at"));

        ProviderKeys.StoredKey again = keys.stored(provider, UUID.fromString(id)).orElseThrow();
        assertEquals(ELSEWHERE, again.provider().baseUrl(), "the next check goes to the new address");
        assertTrue(keys.recordRefused(again));
    }

    /** The secret was accepted at the old address only, so it is not stored for the new one. */
    @Test
    void aNewSecretWhoseProviderMovedDuringItsTestIsAConflict() throws Exception {
        String id = added();
        String ciphertext = column(id, "api_key");

        whileTheProviderMoves(() -> answered(given().contentType("application/json").body(input(NEW_SECRET))
                .when().put(path() + "/" + id).then().statusCode(409).body(containsString("address"))));

        assertEquals(ciphertext, column(id, "api_key"), "the old secret stays");
    }

    @Test
    void anAddedKeyWhoseProviderMovedDuringItsTestIsAConflict() throws Exception {
        whileTheProviderMoves(() -> answered(given().contentType("application/json").body(input(SECRET))
                .when().post(path()).then().statusCode(409).body(containsString("address"))));

        given().when().get(path()).then().statusCode(200).body("$", hasSize(0));
    }

    /** With no new secret nothing was tested, so a new address is no reason to refuse a new name. */
    @Test
    void aRenameDoesNotAskWhereTheKeyWasTested() {
        UUID id = UUID.fromString(added());

        assertTrue(keys.update(new ProviderKeys.TestedAt(provider, ELSEWHERE), id,
                new ProviderKeys.KeyInput(label + "-renamed", null, null, null)).isPresent());
    }

    /** The listing names an endpoint and its keys, so a viewer reads none of it. */
    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void aViewerMayDoNothingHere() {
        given().when().get(path()).then().statusCode(403);
        given().contentType("application/json").body(input(SECRET)).when().post(path()).then().statusCode(403);
        given().contentType("application/json").body(input(SECRET)).when().put(path() + "/" + UUID.randomUUID())
                .then().statusCode(403);
        given().when().post(path() + "/" + UUID.randomUUID() + "/check").then().statusCode(403);
    }

    // ---- fixture -------------------------------------------------------------

    /**
     * Runs a request against a vendor that moves the provider before it accepts the secret. The app read the address
     * to make that call, and it stores nothing before the answer, so the move is always between the two.
     */
    private void whileTheProviderMoves(Runnable request) throws Exception {
        AtomicInteger tried = new AtomicInteger();
        HttpServer moving = HttpServer.create(new InetSocketAddress(0), 0);
        moving.createContext("/", exchange -> {
            tried.incrementAndGet();
            try {
                moveTheProvider();
            } catch (SQLException e) {
                throw new IOException(e); // no answer, so the test fails
            }
            byte[] accepted = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, accepted.length);
            exchange.getResponseBody().write(accepted);
            exchange.close();
        });
        moving.start();
        try {
            sql("UPDATE llm_provider SET base_url = ? WHERE id = ?", "http://localhost:" + moving.getAddress().getPort(),
                    provider);
            request.run();
        } finally {
            moving.stop(0);
        }
        assertEquals(1, tried.get(), "the secret was tried at the old address");
    }

    private void moveTheProvider() throws SQLException {
        sql("UPDATE llm_provider SET base_url = ? WHERE id = ?", ELSEWHERE, provider);
    }

    private String path() {
        return "/api/llm-providers/" + provider + "/keys";
    }

    private Map<String, Object> input(String apiKey) {
        Map<String, Object> input = new HashMap<>();
        input.put("label", label);
        input.put("apiKey", apiKey);
        return input;
    }

    private String added() {
        return given().contentType("application/json").body(input(SECRET))
                .when().post(path()).then().statusCode(201).extract().path("id");
    }

    private ValidatableResponse check(String id) {
        return given().when().post(path() + "/" + id + "/check").then().statusCode(200);
    }

    /** No answer of this API, a refusal included, holds a secret. */
    private static ValidatableResponse answered(ValidatableResponse response) {
        return response.body(not(containsString("never-returned")));
    }

    private void vendorAnswers(int status) {
        vendor.stubFor(get(urlEqualTo("/models")).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody("{\"data\":[]}")));
    }

    private HarnessCredentialPool.PoolMember picked() {
        return assertInstanceOf(Selection.Chosen.class, pool.selectForProvider(provider)).member();
    }

    private UUID aProvider() throws SQLException {
        UUID id = UUID.randomUUID();
        sql("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                + " VALUES (?, 'TEST-keys', 'openai', ?, TRUE, FALSE)", id, vendor.baseUrl());
        return id;
    }

    private String column(String id, String name) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT CAST(" + name + " AS text) FROM harness_credential WHERE id = ?")) {
            ps.setObject(1, UUID.fromString(id));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private void sql(String statement, Object... params) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }
}
