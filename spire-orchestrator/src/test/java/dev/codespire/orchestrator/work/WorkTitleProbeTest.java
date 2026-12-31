package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import dev.codespire.worksource.WorkSource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-title-viewer", roles = "spire-viewer")
class WorkTitleProbeTest extends WorkTitleAccessFixture {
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
        StubMapping listRefusal = answer(PROBE_LIST, aResponse().withStatus(status));
        forge.resetRequests();

        for (int attempt = 1; attempt <= 3; attempt++) {
            assertFalse(scanner.scan(source));
            assertEquals("scan_unavailable", sources.get(source).orElseThrow().health());
            assertEquals(Map.of(), shown(other));
            assertEquals(attempt, reads(path));
            assertEquals(attempt, reads(PROBE_LIST));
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
        assertEquals(1, reads(PROBE_LIST));
    }

    /** The list cannot be read for another reason than access, so nothing is known about the other tickets. */
    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void aListThatFailsAfterARefusedTicketHidesNoOtherTitle(int status) throws Exception {
        discoverIdle();
        String other = otherTitle();
        answer(path, aResponse().withStatus(410));
        answer(PROBE_LIST, aResponse().withStatus(status));

        given().get("/api/work-items/" + itemId + "/tracker").then().statusCode(503);

        assertEquals(Map.of(other, "TEST-other-title"), shown(other));
    }

    /** One client asks the list once, however many of its tickets are refused. */
    @Test
    void aClientAsksTheListOnce() throws Exception {
        discoverIdle();
        answer(path, aResponse().withStatus(410));
        answer(PROBE_LIST, okJson(mapper.createArrayNode().add(ticket()).toString()));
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

        assertEquals(1, reads(PROBE_LIST));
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
        answer(PROBE_LIST, status == 200 ? okJson("[]") : status == 429
                ? aResponse().withStatus(429).withHeader("Retry-After", "1200") : aResponse().withStatus(status));
        WorkSource client = sources.client(sources.get(source).orElseThrow());
        forge.resetRequests();

        var failed = assertInstanceOf(WorkEvidence.class, WorkEvidence.intake(() -> client, issue, null));
        assertEquals("tracker_unavailable", failed.failure());
        assertEquals(2, reads(path));
        assertEquals(1, reads(PROBE_LIST));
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
}
