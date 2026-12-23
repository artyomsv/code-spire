package dev.codespire.orchestrator.factory;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pool's operator surface (FR-F12).
 *
 * <p>Admin by ADR-022's THIRD rule rather than its first: this is configuration, so even the listing
 * is admin — a pool listing is an inventory of every model endpoint this deployment reaches, which is
 * the argument that made every other registry's reads admin-only.
 */
@QuarkusTest
class HarnessCredentialResourceTest {

    private static final String SECRET = "TEST-agent-key-never-returned";

    @Inject
    HarnessCredentialPool pool;

    private static String added() {
        return TestPoolKeys.add("TEST-pool-res-" + UUID.randomUUID(), "openai", SECRET).toString();
    }

    /**
     * The key goes in and never comes back, and that is a property of the view type rather than of
     * remembering to strip it — {@code MemberView} has no field for one.
     */
    @Test
    @TestSecurity(user = "op", roles = "spire-admin")
    void aKeyIsWriteOnly() {
        String id = added();

        given().when().get("/api/harness-credentials")
                .then().statusCode(200)
                .body(containsString(id))
                .body(not(containsString(SECRET)));
    }

    /** A key is added under its provider, which holds the URL: this path has no provider to give it. */
    @Test
    @TestSecurity(user = "op", roles = "spire-admin")
    void aKeyIsNotAddedHere() {
        given().contentType("application/json").body("{\"label\":\"TEST-pool-nowhere\",\"type\":\"openai\"}")
                .when().post("/api/harness-credentials").then().statusCode(405);
    }

    /**
     * Disabling a member must not destroy what it paid for.
     *
     * <p>A {@code factory_run} row holds its member by foreign key, so a hard delete would take a
     * finished run's attribution with it — the same call ADR-024 made when a delete button turned out
     * to be destroying a charge ledger.
     */
    @Test
    @TestSecurity(user = "op", roles = "spire-admin")
    void aMemberIsDisabledRatherThanDeleted() {
        String id = added();

        given().when().delete("/api/harness-credentials/" + id).then().statusCode(204);
        // Still listed, so the row an attribution points at is still there -- AND actually disabled.
        // Asserting only the listing let a mutation that stopped setting enabled=false pass.
        given().when().get("/api/harness-credentials")
                .then().statusCode(200)
                .body(containsString(id))
                .body("find { it.id == '" + id + "' }.enabled", org.hamcrest.Matchers.is(false));

        // And it comes back, because disabling is not deletion.
        given().when().post("/api/harness-credentials/" + id + "/enable").then().statusCode(204);
        given().when().get("/api/harness-credentials")
                .then().statusCode(200)
                .body("find { it.id == '" + id + "' }.enabled", org.hamcrest.Matchers.is(true));
    }

    @Test
    @TestSecurity(user = "op", roles = "spire-admin")
    void clearingARejectionOnAHealthyMemberIsNotFound() {
        // The operator action reports that it found nothing to clear, rather than answering success
        // for a member that was never refused.
        String id = added();

        given().when().post("/api/harness-credentials/" + id + "/clear-rejection")
                .then().statusCode(404);
    }

    /** "Rest longer" on a seat that rests for three days once brought it back after the default 15 minutes. */
    @Test
    @TestSecurity(user = "op", roles = "spire-admin")
    void aRestByHandNeverShortensALongerOne() {
        String id = added();
        Instant inThreeDays = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        TestPoolKeys.markRateLimited(UUID.fromString(id), inThreeDays);

        assertEquals(inThreeDays, restedUntil(id));

        assertEquals(inThreeDays, pool.list().stream().filter(member -> member.id().toString().equals(id))
                .findFirst().orElseThrow().rateLimitedUntil(), "the stored rest is the one that was answered");
    }

    @Test
    @TestSecurity(user = "op", roles = "spire-admin")
    void aRestByHandAnswersWhenTheMemberComesBack() {
        String id = added();

        assertTrue(restedUntil(id).isAfter(Instant.now()));

        TestPoolKeys.markRejected(UUID.fromString(id));
        given().when().post("/api/harness-credentials/" + id + "/rest").then().statusCode(404);
    }

    private static Instant restedUntil(String id) {
        String until = given().when().post("/api/harness-credentials/" + id + "/rest")
                .then().statusCode(200).extract().path("restingUntil");
        return Instant.parse(until);
    }

    @Test
    @TestSecurity(user = "op", roles = "spire-admin")
    void anUnknownIdIsNotFoundAndAMalformedOneIsABadRequest() {
        given().when().delete("/api/harness-credentials/" + UUID.randomUUID()).then().statusCode(404);
        given().when().delete("/api/harness-credentials/not-a-uuid").then().statusCode(400);
    }

    @Test
    @TestSecurity(user = "viewer", roles = "spire-viewer")
    void aViewerMayNotEvenListThePool() {
        // Configuration, so the READ is admin too: the listing names every model endpoint this
        // deployment reaches, which is an inventory rather than an absence of secrets.
        given().when().get("/api/harness-credentials").then().statusCode(403);
    }
}
