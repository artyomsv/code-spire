package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The keys of one provider, over the API and against a stand-in vendor: a new secret is tried before it is stored, a
 * changed key keeps its id, and only the vendor's own refusal takes a key out of use.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ProviderKeyResourceTest extends ProviderKeyResourceFixture {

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
        answered(given().when().get(path()).then().statusCode(200)).body("$", hasSize(1)).body("[0].id", is(id))
                .body("[0].secretVersion", is(1));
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
        given().contentType("application/json").body(input(null)).when().post(elsewhere + "/check")
                .then().statusCode(404);

        assertEquals(0, vendor.getAllServeEvents().size(), "a secret is not sent for a key that is not there");
    }

    /** The listing names an endpoint and its keys, so a viewer reads none of it. */
    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void aViewerMayDoNothingHere() {
        given().when().get(path()).then().statusCode(403);
        given().contentType("application/json").body(input(SECRET)).when().post(path()).then().statusCode(403);
        given().contentType("application/json").body(input(SECRET)).when().put(path() + "/" + UUID.randomUUID())
                .then().statusCode(403);
        given().contentType("application/json").body(input(null))
                .when().post(path() + "/" + UUID.randomUUID() + "/check").then().statusCode(403);
    }
}
