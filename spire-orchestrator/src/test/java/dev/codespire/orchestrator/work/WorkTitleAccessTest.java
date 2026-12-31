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
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;

/** Stored titles are hidden while the tracker refuses the account, and only then (artyomsv/code-spire#643, ADR-043). */
@QuarkusTest
@TestSecurity(user = "TEST-title-viewer", roles = "spire-viewer")
class WorkTitleAccessTest extends WorkItemTitleFixture {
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

    /** The item's own page reads the ticket. It hides that ticket alone. */
    @ParameterizedTest
    @ValueSource(ints = {404, 410})
    void aRefusedTicketHidesItsOwnTitleUntilItIsReadAgain(int status) throws Exception {
        discoverIdle();
        String other = otherTitle();
        StubMapping refusal = answer(path, aResponse().withStatus(status));

        given().get("/api/work-items/" + itemId + "/tracker").then().statusCode(503);

        assertEquals(Map.of(other, "TEST-other-title"), shown(other));

        forge.removeStub(refusal);
        given().get("/api/work-items/" + itemId + "/tracker").then().statusCode(200);

        assertEquals(TITLE, title());
    }

    /** 403: a token that lost only its right to read issues. The repository itself still answers in both cases. */
    @ParameterizedTest
    @ValueSource(ints = {403, 410})
    void aPendingBatchStillFindsThatEveryTicketIsRefused(int status) throws Exception {
        discoverIdle();
        String other = otherTitle();
        stagePending();
        StubMapping ticketRefusal = answer(path, aResponse().withStatus(status));
        StubMapping listRefusal = answer(listing(), aResponse().withStatus(status));
        forge.resetRequests();

        for (int attempt = 1; attempt <= 3; attempt++) {
            assertFalse(scanner.scan(source));
            assertEquals("scan_unavailable", sources.get(source).orElseThrow().health());
            assertEquals(Map.of(), shown(other));
            assertEquals(attempt, reads(path));
            assertEquals(attempt, reads(listing()));
            assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND failures=1", source));
        }

        forge.removeStub(ticketRefusal);
        forge.removeStub(listRefusal);
        assertTrue(scanner.scan(source), "the batch goes on");
        assertTrue(scanner.scan(source), "the next pass reads the list");
        assertEquals(TITLE, title());
    }

    /** A ticket returns 410 and the same account can still list the source. */
    @Test
    void aPendingTicketThatIsRefusedAloneHidesNoOtherTitle() throws Exception {
        discoverIdle();
        String other = otherTitle();
        stagePending();
        answer(path, aResponse().withStatus(410));
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertEquals(0, pendingTickets());

        assertEquals(Map.of(other, "TEST-other-title"), shown(other));
        assertEquals(1, reads(listing()));
    }

    /** The list cannot be read for another reason than access, so nothing is known about the other tickets. */
    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void aListThatFailsAfterARefusedTicketHidesNoOtherTitle(int status) throws Exception {
        discoverIdle();
        String other = otherTitle();
        answer(path, aResponse().withStatus(410));
        answer(listing(), aResponse().withStatus(status));

        given().get("/api/work-items/" + itemId + "/tracker").then().statusCode(503);

        assertEquals(Map.of(other, "TEST-other-title"), shown(other));
    }

    /** One client asks the list once, however many of its tickets are refused. */
    @Test
    void aClientAsksTheListOnce() throws Exception {
        discoverIdle();
        answer(path, aResponse().withStatus(410));
        WorkSource client = sources.client(sources.get(source).orElseThrow());
        forge.resetRequests();

        var first = WorkEvidence.closureOnly(() -> client, issue).reading();
        assertEquals(WorkSource.Fetch.Refusal.GONE, first.access().ticket());
        assertEquals(WorkTitleAccess.Check.LISTED, first.access().check());
        assertEquals(2, first.requests());
        assertNull(title(), "a row on the probe page cannot undo the refusal");

        var second = WorkEvidence.intake(() -> client, issue, null).reading();
        assertEquals(WorkTitleAccess.Check.SUPPRESSED, second.access().check());
        assertEquals(1, second.requests());

        assertEquals(1, reads(listing()));
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 403, 429, 503})
    void theSecondTicketReadCarriesItsOwnProbe(int status) throws Exception {
        discoverIdle();
        String scenario = source.toString();
        forge.stubFor(get(urlEqualTo(path)).inScenario(scenario).whenScenarioStateIs("Started")
                .willSetStateTo("refused").willReturn(okJson(ticket().toString())));
        forge.stubFor(get(urlEqualTo(path)).inScenario(scenario).whenScenarioStateIs("refused")
                .willReturn(aResponse().withStatus(404)));
        answer(listing(), status == 200 ? okJson("[]") : status == 429
                ? aResponse().withStatus(429).withHeader("Retry-After", "1200") : aResponse().withStatus(status));
        WorkSource client = sources.client(sources.get(source).orElseThrow());
        forge.resetRequests();

        var failed = assertInstanceOf(WorkEvidence.class, WorkEvidence.intake(() -> client, issue, null));
        assertEquals("tracker_unavailable", failed.failure());
        assertEquals(2, reads(path));
        assertEquals(1, reads(listing()));
        assertEquals(4, failed.reading().requests());
        var access = failed.reading().access();
        assertEquals(WorkSource.Fetch.Refusal.NOT_FOUND, access.ticket());
        assertEquals(switch (status) {
            case 200 -> WorkTitleAccess.Check.LISTED;
            case 403 -> WorkTitleAccess.Check.REFUSED;
            case 429 -> WorkTitleAccess.Check.LIMITED;
            default -> WorkTitleAccess.Check.INCONCLUSIVE;
        }, access.check());
        assertEquals(status == 429, access.probeRetryAt() != null);
        assertNull(title());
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

    /** Another item of the source with a title of its own. */
    private String otherTitle() throws SQLException {
        String other = copyItem(itemId);
        try (Connection c = dataSource.getConnection()) {
            titles.refresh(c, Map.of(other, seen("TEST-other-title", 0)));
        }
        return other;
    }

    private Map<String, String> shown(String other) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return titles.read(c, List.of(itemId, other));
        }
    }

    /** A new policy makes the scan read the listed ticket itself; that read fails once, so the ticket stays pending. */
    private void stagePending() throws SQLException {
        execute("UPDATE work_repository_policy SET revision=revision+1 WHERE repository_id=?", repository);
        StubMapping outage = answer(path, aResponse().withStatus(503));
        assertFalse(scanner.scan(source));
        forge.removeStub(outage);
        assertEquals(1, pendingTickets());
        assertEquals(TITLE, title());
    }

    private long pendingTickets() throws SQLException {
        return count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source);
    }

    private int reads(String url) {
        return forge.findAll(getRequestedFor(urlEqualTo(url))).size();
    }

    private String listing() {
        return "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=1";
    }

    private StubMapping answer(String url, ResponseDefinitionBuilder response) {
        return forge.stubFor(get(urlEqualTo(url)).willReturn(response));
    }
}
