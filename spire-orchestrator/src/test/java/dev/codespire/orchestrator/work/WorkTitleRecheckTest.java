package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;

/** Tickets that a finished scan pass did not return are read again, a few at a time (artyomsv/code-spire#643, ADR-043). */
@QuarkusTest
@TestSecurity(user = "TEST-title-viewer", roles = "spire-viewer")
class WorkTitleRecheckTest extends WorkTitleRecheckFixture {
    @Test
    void aTicketThatTheListLeavesOutAndTheTrackerRefusesIsHidden() throws Exception {
        discoverIdle();
        WorkItemEvent before = store.load(itemId);
        int events = store.history(itemId).size();
        answer(path, aResponse().withStatus(404));

        pass();

        assertNull(title());
        given().get("/api/work-items?status=not_eligible&repo=" + repository).then().statusCode(200)
                .body("items.id", equalTo(List.of(itemId))).body("items[0].title", nullValue());
        given().get("/api/work-items/" + itemId).then().statusCode(200).body("title", nullValue());
        assertEquals("healthy", sources.get(source).orElseThrow().health());
        assertEquals(before, store.load(itemId));
        assertEquals(events, store.history(itemId).size(), "a title is no workflow fact");

        pass();
        assertEquals(1, reads(path), "a hidden title keeps its place in the line, or it could not come back");
        assertNull(title());
    }

    @jakarta.inject.Inject WorkTitleRecheck accessChecks;

    @Test
    void incompletePassStillRechecksAccessAfterTheLastWatermark() throws Exception {
        discoverIdle();
        answer(path, aResponse().withStatus(404));
        execute("UPDATE work_source SET scan_watermark=now()-interval '1 day',scan_incomplete=true,"
                + "scan_pass_started_at=now(),scan_pass_basis='test' WHERE id=?", source);
        try (Connection c = dataSource.getConnection()) {
            WorkScanPass.finish(c, source, "test");
        }
        accessChecks.afterScan(source);
        assertNull(title());
    }

    @Test
    void aTicketThatAnswersKeepsItsPresentTitle() throws Exception {
        ObjectNode idle = discoverIdle();
        WorkItemEvent before = store.load(itemId);
        answer(path, okJson(idle.deepCopy().put("title", RENAMED).put("updated_at", CHANGED.plusSeconds(60).toString()).toString()));

        pass();

        assertEquals(RENAMED, title());
        assertEquals(before, store.load(itemId));
    }

    @Test
    void aTicketThatIsReadAgainGivesTheNamesOfItsLabelsToo() throws Exception {
        discoverIdle();
        kept(1);
        String omitted = extraItems.getLast();
        try (Connection c = dataSource.getConnection()) {
            assertEquals(Map.of(), titles.labels(c, List.of(omitted)));

            pass();

            assertEquals(Map.of(omitted, Set.of(LABEL)), titles.labels(c, List.of(omitted)));
        }
    }

    /** No list names a closed ticket, so its turn is what brings its title back. */
    @Test
    void afterARefusalOfTheSourceEachHiddenTicketComesBackInItsTurn() throws Exception {
        discoverIdle();
        kept(3);
        answer(listing(1), aResponse().withStatus(403));
        assertFalse(scanner.scan(source));
        assertEquals(Map.of(), shown());

        pass();
        assertEquals(WorkTitleRecheck.TICKETS_PER_PASS, shown().size());
        pass();
        assertEquals(4, shown().size());
    }

    /** Six titles: each pass takes the three that were checked longest ago, so the seventh read is the first ticket again. */
    @Test
    void eachPassReadsNoMoreThanTheConstantAndEveryTitleHasItsTurn() throws Exception {
        discoverIdle();
        List<String> line = kept(5);
        line.addFirst(path);
        checkedAt(itemId, 0);

        pass();
        assertRead(line, 1, 1, 1, 0, 0, 0);
        pass();
        assertRead(line, 0, 0, 0, 1, 1, 1);
        pass();
        assertRead(line, 1, 1, 1, 0, 0, 0);
    }

    /** The list shows that the account may still see it. */
    @Test
    void aTicketThatThePassReturnedIsNotReadAgain() throws Exception {
        ObjectNode idle = discoverLeftOut();
        List<String> omitted = kept(1);
        checkedAt(itemId, 0);

        scan(idle);

        assertEquals(0, reads(path));
        assertRead(omitted, 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"wait a minute", "429", "503"})
    void theFirstRateLimitEndsTheRoundAndHidesNothing(String kind) throws Exception {
        discoverIdle();
        List<String> line = kept(3);
        answer(line.getFirst(), kind.equals("wait a minute") ? aResponse().withStatus(403).withHeader("Retry-After", "60")
                : aResponse().withStatus(Integer.parseInt(kind)));

        pass();

        assertRead(line, 1, 0, 0);
        assertEquals(4, shown().size());
        if (kind.equals("503")) assertEquals("healthy", sources.get(source).orElseThrow().health());
        else {
            assertEquals(WorkRateWait.REASON, sources.get(source).orElseThrow().health());
            forge.resetRequests();
            assertFalse(scanner.scan(source), "the limit is on the account, so the scan waits too");
            assertEquals(List.of(), forge.getAllServeEvents());
            execute("UPDATE work_source SET scan_resume_at=NULL WHERE id=?", source);
        }

        pass();
        assertEquals(0, reads(line.getFirst()), "it went to the end of the line");
        assertEquals(1, reads(line.get(1)));
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 429, 503})
    void aFailedPassReadsNoTicketAgain(int status) throws Exception {
        discoverIdle();
        List<String> line = kept(1);
        answer(listing(1), status == 403 ? aResponse().withStatus(403).withHeader("Retry-After", "60") : aResponse().withStatus(status));
        forge.resetRequests();

        assertFalse(scanner.scan(source));

        assertRead(line, 0);
        assertEquals(2, shown().size());
    }

    @Test
    void onlyTheLastPageOfAPassReadsTicketsAgain() throws Exception {
        discoverIdle();
        List<String> line = kept(1);
        answer(listing(1), okJson("[]").withHeader("Link", "<" + forge.baseUrl() + listing(2) + ">; rel=\"next\""));
        answer(listing(2), okJson("[]"));
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertRead(line, 0);
        assertTrue(scanner.scan(source));
        assertRead(line, 1);
    }

    /** The client and the three tickets, beside the client and the list of the pass itself. */
    @Test
    void theReadsAreCountedInTheBudgetOfTheScan() throws Exception {
        discoverIdle();
        kept(3);
        checkedAt(itemId, 200);
        spend(0);

        pass();

        assertEquals(2 + 1 + 3, forge.getAllServeEvents().size());
        assertEquals(6, spent());
    }

    /** The client asks the list once after the first refusal, however many tickets are refused. */
    @Test
    void theListThatARefusedTicketAsksForIsCountedOnce() throws Exception {
        discoverIdle();
        List<String> line = kept(3);
        checkedAt(itemId, 200);
        answer(line.get(0), aResponse().withStatus(404));
        answer(line.get(1), aResponse().withStatus(404));
        spend(0);

        pass();

        assertRead(line, 1, 1, 1);
        assertEquals(2 + 1 + 3 + 1, forge.getAllServeEvents().size());
        assertEquals(7, spent());
    }

    /** A round of three needs five at most. The tickets keep their places, so nothing is lost but time. */
    @Test
    void aBudgetWithNoRoomForTheRoundLeavesItToALaterPass() throws Exception {
        discoverIdle();
        List<String> line = kept(3);
        checkedAt(itemId, 200);
        spend(WorkScanWaits.REQUEST_BUDGET - 2 - 4);

        pass();

        assertRead(line, 0, 0, 0);
        assertEquals("healthy", sources.get(source).orElseThrow().health(), "the pass is done, so nothing waits");
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_resume_at IS NULL", source));

        spend(WorkScanWaits.REQUEST_BUDGET - 2 - 5);
        pass();
        assertRead(line, 1, 1, 1);
    }

    /** The next window begins with the round, whatever its scan does then. */
    @Test
    void aRoundThatHadNoRoomGoesBeforeTheNextScan() throws Exception {
        discoverIdle();
        List<String> line = kept(3);
        checkedAt(itemId, 200);
        spend(WorkScanWaits.REQUEST_BUDGET - 2 - 4);
        pass();
        assertRead(line, 0, 0, 0);
        expectFullPass();
        answer(listing(1), aResponse().withStatus(503));
        forge.resetRequests();

        nextWindow();
        assertFalse(scanner.scan(source));

        assertRead(line, 1, 1, 1);
        assertEquals(1 + 3 + 2, spent());
    }

    /** A source with a ticket that always fails never ends a pass normally, so the end of a pass may not be the only turn. */
    @Test
    void aSourceWhosePassesFailStillHasARoundInEachWindow() throws Exception {
        discoverIdle();
        List<String> line = kept(4);
        checkedAt(itemId, 200);
        answer(listing(1), aResponse().withStatus(503));
        assertFalse(scanner.scan(source));
        forge.resetRequests();

        nextWindow();
        assertFalse(scanner.scan(source));
        assertRead(line, 1, 1, 1, 0);
        assertFalse(scanner.scan(source));
        assertRead(line, 1, 1, 1, 0);

        nextWindow();
        assertFalse(scanner.scan(source));
        assertEquals(1, reads(line.get(3)));
    }

    @Test
    void aRoundThatIsDueWaitsForTheRateLimitAndMeetsItBeforeTheScan() throws Exception {
        discoverIdle();
        List<String> line = kept(3);
        answer(listing(1), aResponse().withStatus(503));
        assertFalse(scanner.scan(source));
        nextWindow();
        execute("UPDATE work_source SET scan_resume_at=now()+interval '1 hour' WHERE id=?", source);
        forge.resetRequests();

        assertFalse(scanner.scan(source));
        assertEquals(List.of(), forge.getAllServeEvents());

        execute("UPDATE work_source SET scan_resume_at=NULL WHERE id=?", source);
        answer(line.getFirst(), aResponse().withStatus(429));
        assertFalse(scanner.scan(source));
        assertRead(line, 1, 0, 0);
        assertEquals(0, reads(listing(1)), "the scan does not ask an account that was just refused");
        assertEquals(WorkRateWait.REASON, sources.get(source).orElseThrow().health());
    }

    /** The list of changes names nothing. That is an answer, and it says nothing for or against any title: only the reads of the tickets do. */
    @Test
    void aPassForChangesThatNamesNothingHidesAndShowsNothing() throws Exception {
        discoverIdle();
        List<String> line = kept(1);
        pass();
        pass();
        assertEquals(1, changesAsked());
        assertEquals(2, shown().size());

        execute("UPDATE work_source SET titles_refused_at=now() WHERE id=?", source);
        answer(line.getFirst(), aResponse().withStatus(503));
        pass();
        assertEquals(1, changesAsked());
        assertRead(line, 1);
        assertEquals(0, reads(path), "the round ended at the first ticket");
        assertEquals(Map.of(), shown());
        assertEquals("healthy", sources.get(source).orElseThrow().health());

        pass();
        assertEquals(1, reads(path));
        assertEquals(Set.of(itemId), shown().keySet());
    }

    private int changesAsked() {
        return forge.findAll(getRequestedFor(urlPathEqualTo("/repos/" + scope + "/issues")).withQueryParam("since", matching(".+"))).size();
    }

    private void spend(int requests) throws SQLException {
        executeWith("UPDATE work_source SET scan_spent=?,scan_spent_since=now() WHERE id=?", requests, source);
    }

    /** The window of the requests so far is over. */
    private void nextWindow() throws SQLException {
        execute("UPDATE work_source SET scan_spent_since=now()-interval '6 minutes' WHERE id=?", source);
    }

    private long spent() throws SQLException {
        return count("SELECT scan_spent FROM work_source WHERE id=?", source);
    }

    private void assertRead(List<String> paths, Integer... expected) {
        assertEquals(List.of(expected), paths.stream().map(this::reads).toList());
    }

    private String listing(int page) {
        return "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=" + page;
    }
}
