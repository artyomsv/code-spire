package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.HarnessCredentialPool.PoolMember;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A stored key belongs to the address it was accepted at. After its provider moves it waits, and only a check that passes
 * at the new address, a new secret, or the old address brings it back.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class AcceptedKeyAddressTest extends TwoHostsFixture {

    @Test
    void aKeyWaitsAfterAMoveAndTheListSaysSo() throws SQLException {
        String id = added();
        assertWaits(false);
        moveToTheOtherHost();

        assertWaits(true);
        given().when().get("/api/llm-providers/" + provider).then().statusCode(200).body("usableKeys", is(0));
        nobodyWasAsked();

        TestPoolKeys.moveTo(provider, vendor.baseUrl());
        assertWaits(false);
        assertEquals(UUID.fromString(id), picked().id(), "moved back, it works with no action");
    }

    @Test
    void aTrailingSlashIsNoMove() {
        String id = added();
        TestPoolKeys.moveTo(provider, vendor.baseUrl() + "/");

        assertWaits(false);
        assertEquals(UUID.fromString(id), picked().id());
    }

    /** It is about the name and the money, so it says nothing about where the secret may go. */
    @Test
    void aNewLabelAndBudgetAcceptNoAddress() {
        String id = added();
        moveToTheOtherHost();
        Map<String, Object> settings = input(null);
        settings.put("budgetMillicents", 500_000);

        given().contentType("application/json").body(settings).when().put(path() + "/" + id).then().statusCode(200)
                .body("waitsForCheck", is(true));

        assertWaits(true);
    }

    @Test
    void aPassingCheckAcceptsTheNewAddress() throws SQLException {
        String id = added();
        moveToTheOtherHost();

        checkAt(otherHost.baseUrl(), id).statusCode(200).body("ok", is(true));

        otherHost.verify(1, getRequestedFor(urlEqualTo("/models"))
                .withHeader("Authorization", equalTo("Bearer " + SECRET)));
        vendor.verify(0, anyRequestedFor(anyUrl()));
        assertWaits(false);
        PoolMember member = picked();
        assertEquals(UUID.fromString(id), member.id());
        assertEquals(otherHost.baseUrl(), member.baseUrl());
        assertNull(column(id, "key_changed_at"), "the secret is the same");
    }

    /** The new host does not know the key. That is no fault of the key, so the old address still brings it back. */
    @Test
    void aCheckThatDoesNotPassAcceptsNothingAndMarksNothing() throws SQLException {
        String id = added();
        moveToTheOtherHost();
        for (int answer : new int[] {401, 403, 500}) {
            otherHostAnswers(answer);
            checkAt(otherHost.baseUrl(), id).statusCode(200).body("ok", is(false));

            assertEquals(new Selection.AddressChanged(1), pool.selectForProvider(provider), "status " + answer);
            assertNull(column(id, "rejected_at"), "status " + answer);
        }

        TestPoolKeys.moveTo(provider, vendor.baseUrl());
        assertEquals(UUID.fromString(id), picked().id());
    }

    @Test
    void aReplacedKeyIsAcceptedWhereItsNewSecretWasTested() {
        String id = added();
        moveToTheOtherHost();

        given().contentType("application/json").body(inputAt(otherHost.baseUrl(), NEW_SECRET))
                .when().put(path() + "/" + id).then().statusCode(200).body("waitsForCheck", is(false));

        assertEquals(NEW_SECRET, picked().apiKey());
        TestPoolKeys.moveTo(provider, vendor.baseUrl());
        assertEquals(new Selection.AddressChanged(1), pool.selectForProvider(provider),
                "the old address never accepted this secret");
    }

    private void assertWaits(boolean waits) {
        given().when().get(path()).then().statusCode(200).body("[0].waitsForCheck", is(waits));
        if (waits) {
            assertEquals(new Selection.AddressChanged(1), pool.selectForProvider(provider));
        }
    }
}
