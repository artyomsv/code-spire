package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.worksource.WorkSource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;

/** Stored titles are hidden while the tracker refuses the account, and only then (artyomsv/code-spire#643, ADR-043). */
@QuarkusTest
@TestSecurity(user = "TEST-title-viewer", roles = "spire-viewer")
class WorkTitleAccessTest extends WorkTitleAccessFixture {
    /** The repository is refused before its list is asked for. */
    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404})
    void aRefusedRepositoryHidesItsTitlesUntilItIsReadAgain(int status) throws Exception {
        ObjectNode idle = discoverIdle();
        byte[] stored = ciphertext();
        StubMapping refusal = answer("/repos/" + scope, aResponse().withStatus(status));

        assertFalse(scanner.scan(source));

        assertNull(title());
        given().get("/api/work-items?status=not_eligible&repo=" + repository).then().statusCode(200)
                .body("items.id", equalTo(List.of(itemId))).body("items[0].title", nullValue());
        given().get("/api/work-items/" + itemId).then().statusCode(200).body("title", nullValue());

        forge.removeStub(refusal);
        scan(idle);

        assertEquals(TITLE, title());
        assertArrayEquals(stored, ciphertext(), "it was hidden, not deleted");
    }

    /** GitHub still answers for the repository, and 410 for its issues. */
    @Test
    void issuesThatAreSwitchedOffHideTheTitlesAndKeepTheItem() throws Exception {
        ObjectNode idle = discoverIdle();
        WorkItemEvent before = store.load(itemId);
        StubMapping refusal = answer(listing(), aResponse().withStatus(410));

        assertFalse(scanner.scan(source));

        assertNull(title());
        assertEquals(before, store.load(itemId));
        given().get("/api/work-items?status=not_eligible&repo=" + repository).then().statusCode(200)
                .body("items.id", equalTo(List.of(itemId))).body("items[0].title", nullValue());

        forge.removeStub(refusal);
        scan(idle);

        assertEquals(TITLE, title());
    }

    /** A finished GitHub ticket is not in the list. The scan that ends again reads it, and that read shows its title. */
    @Test
    void aFinishedTicketShowsItsTitleAgainWhenTheListCanBeRead() throws Exception {
        discoverIdle();
        StubMapping refusal = answer(listing(), aResponse().withStatus(403));
        assertFalse(scanner.scan(source));
        assertNull(title());

        forge.removeStub(refusal);
        answer(listing(), okJson("[]"));
        assertTrue(scanner.scan(source));

        assertEquals(TITLE, title());
    }

    /** GitHub answers 410 for more than issues. Only a ticket or the list says something about tickets. */
    @Test
    void goneSomewhereElseHidesNothing() throws Exception {
        discoverIdle();
        answer(path + "/comments?per_page=100&page=1", aResponse().withStatus(410));
        WorkSource client = sources.client(sources.get(source).orElseThrow());
        assertThrows(RuntimeException.class, () -> client.findComment(issue, "TEST-text", "TEST-effect"));

        answer("/repos/" + scope, aResponse().withStatus(410));
        assertFalse(scanner.scan(source));

        assertEquals(TITLE, title());
    }

    /** A ticket that never had a factory label is not read by itself; its place in the list is the successful read. */
    @Test
    void aRefusedTicketThatTheListNamesAgainShowsItsTitle() throws Exception {
        ObjectNode idle = discoverLeftOut();
        answer(path, aResponse().withStatus(404));
        given().get("/api/work-items/" + itemId + "/tracker").then().statusCode(503);
        assertNull(title());

        scan(idle);

        assertEquals(TITLE, title());
    }

    @ParameterizedTest
    @ValueSource(strings = {"wait a minute", "rate limit text", "429", "500", "503", "no answer"})
    void aFailureThatSaysNothingAboutAccessHidesNothing(String kind) throws Exception {
        ResponseDefinitionBuilder failure = failure(kind);
        discoverIdle();

        answer(path, failure);
        given().get("/api/work-items/" + itemId + "/tracker").then().statusCode(503);
        answer(listing(), failure);
        assertFalse(scanner.scan(source));
        answer("/repos/" + scope, failure);
        execute("UPDATE work_source SET scan_resume_at=NULL WHERE id=?", source); // A rate limit makes the scan wait.
        forge.resetRequests();
        assertFalse(scanner.scan(source));
        assertNotEquals(0, reads("/repos/" + scope));

        assertEquals(TITLE, title());
    }

    /** GitHub answers a rate limit with 403 as well. */
    private static ResponseDefinitionBuilder failure(String kind) {
        return switch (kind) {
            case "wait a minute" -> aResponse().withStatus(403).withHeader("Retry-After", "60");
            case "rate limit text" -> aResponse().withStatus(403).withBody("API rate limit exceeded");
            case "no answer" -> aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER);
            default -> aResponse().withStatus(Integer.parseInt(kind));
        };
    }

    /** A slow read with the replaced token must not hide what the new token has seen. */
    @Test
    void aLateRefusalOfAnEarlierTokenHidesNothing() throws Exception {
        ObjectNode idle = discoverIdle();
        WorkSource earlier = sources.client(sources.get(source).orElseThrow());
        providers.update(account, new ProviderInput("TEST-work-account-" + UUID.randomUUID(), "github", forge.baseUrl(), "bearer", null,
                "TEST-new-token", "TEST-bot", true, List.of(), "TEST-bot", null, "FACTORY"));
        scan(idle);
        answer(listing(), aResponse().withStatus(401));
        answer(PROBE_LIST, aResponse().withStatus(401));
        answer(path, aResponse().withStatus(401));

        assertThrows(RuntimeException.class, () -> earlier.listedIssues(null));
        assertTrue(earlier.fetch(issue).accessLost());

        assertEquals(TITLE, title());
    }

    /** A default method of the interface would answer instead of the adapter. */
    @Test
    void everyMethodOfTheTrackerIsDelegated() {
        for (Method method : WorkSource.class.getMethods()) {
            if (Modifier.isStatic(method.getModifiers())) continue;
            assertDoesNotThrow(() -> WorkTitleAccess.Watched.class.getDeclaredMethod(method.getName(), method.getParameterTypes()));
        }
    }

    private String listing() {
        return "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=1";
    }
}
