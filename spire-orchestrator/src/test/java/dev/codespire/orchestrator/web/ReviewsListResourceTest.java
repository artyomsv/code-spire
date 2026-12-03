package dev.codespire.orchestrator.web;

import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.when;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

/** GET /api/reviews answers one page, and refuses a request it cannot answer with a sentence. */
@QuarkusTest
@TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
class ReviewsListResourceTest {

    @Inject
    ReviewProjection projection;

    @Test
    void answersAPageWithItsCountsAndTiles() {
        long pr = ReviewFixtures.newPr();
        ReviewFixtures.seedFailedReview(projection, pr);

        when().get("/api/reviews?filter=failed&q=TESTSHA" + pr + "&limit=10&todayFrom=2026-12-02T00:00:00Z")
                .then().statusCode(200)
                .body("items.id", hasItem(ReviewFixtures.reviewIdFor(pr)))
                .body("total", equalTo(1))
                .body("offset", equalTo(0))
                .body("limit", equalTo(10))
                .body("counts.all", greaterThanOrEqualTo(1))
                .body("counts.failed", greaterThanOrEqualTo(1))
                .body("tiles.needsAttention", greaterThanOrEqualTo(1))
                .body("tiles.inFlight", notNullValue())
                .body("tiles.completedToday", notNullValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"filter=TEST-nope", "todayFrom=yesterday", "limit=201", "offset=-1", "limit=abc"})
    void refusesWhatItCannotAnswer(String query) {
        when().get("/api/reviews?" + query).then().statusCode(400);
    }
}
