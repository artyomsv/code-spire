package dev.codespire.orchestrator.factory;

import com.sun.net.httpserver.HttpServer;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a vendor's answer about a key is worth: a check marks the key or clears it, and an answer about another secret or
 * from another address counts for nothing.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ProviderKeyCheckResourceTest extends ProviderKeyResourceFixture {

    private static final String ELSEWHERE = "https://moved.example.invalid";

    @Inject
    ProviderKeyChecks checks;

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
        ProviderKeyChecks.StoredKey checked = checks.stored(provider, UUID.fromString(id)).orElseThrow();
        given().contentType("application/json").body(input(NEW_SECRET)).when().put(path() + "/" + id)
                .then().statusCode(200);

        assertFalse(checks.recordRefused(checked));

        assertNull(column(id, "rejected_at"));
    }

    /** The provider got another address while the vendor answered: a refusal there says nothing about the new one. */
    @Test
    void anAnswerFromAnOldAddressIsNotRecorded() throws SQLException {
        String id = added();
        ProviderKeyChecks.StoredKey checked = checks.stored(provider, UUID.fromString(id)).orElseThrow();
        moveTheProvider();

        assertFalse(checks.recordRefused(checked));
        assertNull(column(id, "rejected_at"));

        ProviderKeyChecks.StoredKey again = checks.stored(provider, UUID.fromString(id)).orElseThrow();
        assertEquals(ELSEWHERE, again.provider().baseUrl(), "the next check goes to the new address");
        assertFalse(checks.recordRefused(again), "a host that never accepted the key cannot refuse it");
        assertTrue(checks.recordAccepted(again));
        assertTrue(checks.recordRefused(again));
    }

    /** The vendor accepted the key at the old address, and that must not send it to the new one. */
    @Test
    void anAcceptanceFromAnOldAddressAcceptsNoOther() throws SQLException {
        String id = added();
        ProviderKeyChecks.StoredKey checked = checks.stored(provider, UUID.fromString(id)).orElseThrow();
        moveTheProvider();

        assertFalse(checks.recordAccepted(checked));

        assertEquals(new Selection.AddressChanged(1), pool.selectForProvider(provider));
    }

    /** The secret was accepted at the old address only, so it is not stored for the new one. */
    @Test
    void aNewSecretWhoseProviderMovedDuringItsTestIsAConflict() throws Exception {
        String id = added();
        String ciphertext = column(id, "api_key");

        whileTheProviderMoves(shown -> answered(given().contentType("application/json").body(inputAt(shown, NEW_SECRET))
                .when().put(path() + "/" + id).then().statusCode(409).body(containsString("address"))));

        assertEquals(ciphertext, column(id, "api_key"), "the old secret stays");
    }

    @Test
    void anAddedKeyWhoseProviderMovedDuringItsTestIsAConflict() throws Exception {
        whileTheProviderMoves(shown -> answered(given().contentType("application/json").body(inputAt(shown, SECRET))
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

    /**
     * Runs a request against a vendor that moves the provider before it accepts the secret. The app read the address
     * to make that call, and it stores nothing before the answer, so the move is always between the two. The request
     * gets the address the operator saw, which is the one before the move.
     */
    private void whileTheProviderMoves(Consumer<String> request) throws Exception {
        AtomicInteger tried = new AtomicInteger();
        HttpServer moving = HttpServer.create(new InetSocketAddress(0), 0);
        moving.createContext("/", exchange -> {
            tried.incrementAndGet();
            moveTheProvider(); // a failure gives no answer, so the test fails
            byte[] accepted = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, accepted.length);
            exchange.getResponseBody().write(accepted);
            exchange.close();
        });
        moving.start();
        try {
            String shown = "http://localhost:" + moving.getAddress().getPort();
            TestPoolKeys.moveTo(provider, shown);
            request.accept(shown);
        } finally {
            moving.stop(0);
        }
        assertEquals(1, tried.get(), "the secret was tried at the old address");
    }

    private void moveTheProvider() {
        TestPoolKeys.moveTo(provider, ELSEWHERE);
    }

    /** Check on a card that shows the provider's address and the key's secret of now. */
    private ValidatableResponse check(String id) {
        Map<String, Object> shown = Map.of("baseUrl", TestPoolKeys.at(provider).baseUrl(),
                "secretVersion", shownVersion(id));
        return given().contentType("application/json").body(shown)
                .when().post(path() + "/" + id + "/check").then().statusCode(200);
    }
}
