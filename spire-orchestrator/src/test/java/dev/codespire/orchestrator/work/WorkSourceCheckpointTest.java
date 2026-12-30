package dev.codespire.orchestrator.work;

import dev.codespire.worksource.LabelEvent;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.time.Duration;
import java.util.concurrent.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkSourceCheckpointTest extends WorkScanFixture {
    String listing(int page) {
        return "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=" + page;
    }
    void page(int count) {
        var rows=mapper.createArrayNode();for(int i=0;i<count;i++)rows.add(ticket());
        forge.stubFor(get(urlEqualTo(listing(1))).willReturn(okJson(rows.toString())));
    }
    @Test void aPullRequestOnlyPageAdvancesToAMissedLabelWithoutAWebhook() throws Exception {
        var pulls = mapper.createArrayNode();
        for (int i = 1; i <= 100; i++) {
            pulls.addObject().put("id", 60000 + i).put("number", 100 + i).putObject("pull_request");
        }
        String next = "<" + forge.baseUrl() + "/repositories/10001/issues?page=2&after=TEST-cursor>; rel=\"next\"";
        forge.stubFor(get(urlEqualTo(listing(1))).willReturn(okJson(pulls.toString()).withHeader("Link", next)));
        forge.stubFor(get(urlEqualTo(listing(2))).willReturn(okJson(mapper.createArrayNode().add(ticket()).toString())));

        assertTrue(scanner.scan(source));
        var first = sources.get(source).orElseThrow();
        assertEquals("healthy", first.health());
        assertEquals("2", first.cursor());
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_requested", source));
        assertNull(store.load(itemId));
        forge.verify(0, getRequestedFor(urlEqualTo(listing(2))));

        assertTrue(scanner.scan(source));
        var terminal = sources.get(source).orElseThrow();
        assertEquals("healthy", terminal.health());
        assertNull(terminal.cursor());
        assertEquals(0, count("SELECT count(*) FROM work_source WHERE id=? AND scan_requested", source));
        forge.verify(1, getRequestedFor(urlEqualTo(listing(2))));
        var policy = store.load(itemId).policy();
        assertEquals(profile, policy.selected().id());
        var label = policy.applied().getFirst();
        assertEquals(LABEL, label.label());
        assertEquals("900123", label.actorId());
        assertEquals(LabelEvent.Origin.AUDIT_TRAIL, label.origin());
    }
    @Test void checkpointFailureRollsBackAdmissionAndEveryEffect() throws Exception {
        page(1);
        try(Connection c=dataSource.getConnection();Statement statement=c.createStatement()) {
            statement.execute("CREATE FUNCTION TEST_fail_work_checkpoint() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'TEST checkpoint failure after admission'; END; $$");
            statement.execute("CREATE TRIGGER TEST_fail_work_checkpoint BEFORE DELETE ON work_scan_candidate FOR EACH ROW EXECUTE FUNCTION TEST_fail_work_checkpoint()");
        }
        try {
            assertThrows(RuntimeException.class,()->scanner.scan(source));
            assertEquals(0,count("SELECT count(*) FROM event_log WHERE stream_id=?",itemId),"admission must roll back with the checkpoint");
            assertEquals(0,count("SELECT count(*) FROM work_item WHERE id=?",itemId));
            assertEquals(0,count("SELECT count(*) FROM work_item_delivery WHERE work_item_id=?",itemId));
            assertEquals(0,count("SELECT count(*) FROM work_item_outbox WHERE work_item_id=?",itemId));
            assertEquals(0,count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=?",itemId));
            assertEquals(1,count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?",source));
            assertNull(sources.get(source).orElseThrow().cursor());
        } finally {
            try(Connection c=dataSource.getConnection();Statement statement=c.createStatement()) {
                statement.execute("DROP TRIGGER TEST_fail_work_checkpoint ON work_scan_candidate");statement.execute("DROP FUNCTION TEST_fail_work_checkpoint()");
            }
        }
        assertTrue(scanner.scan(source));assertEquals(1,store.history(itemId).size());
        assertEquals(0,count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?",source));
    }
    @Test void unavailableTicketKeepsTheStagedCoordinate() throws Exception {
        page(1);forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(403)));
        assertFalse(scanner.scan(source));assertEquals("scan_unavailable",sources.get(source).orElseThrow().health());
        assertNull(store.load(itemId));assertEquals(1,count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?",source));
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString())));
        forge.stubFor(get(urlEqualTo(listing(1))).willReturn(aResponse().withStatus(503)));
        assertTrue(scanner.scan(source));assertEquals(1,store.history(itemId).size());
    }
    @Test void oversizedCandidatePageCannotStageAnything() throws Exception {
        page(101);assertFalse(scanner.scan(source));assertEquals("scan_unavailable",sources.get(source).orElseThrow().health());
        assertEquals(0,count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?",source));assertNull(store.load(itemId));
    }
    @Test void aSweepStopsAfterTenCommittedCoordinates() throws Exception {
        lists(java.util.stream.IntStream.rangeClosed(61, 71).mapToObj(this::labelled)
                .toArray(com.fasterxml.jackson.databind.node.ObjectNode[]::new));
        assertTrue(scanner.scan(source));
        assertEquals(1,count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?",source));
        assertEquals(1,store.history(id(61)).size());
        assertTrue(scanner.scan(source));assertEquals(0,count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?",source));
    }
    @Test void concurrentReconciliationCommitsOneCheckpoint() throws Exception {
        page(1);forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString()).withFixedDelay(2000)));
        FutureTask<Boolean> first=new FutureTask<>(()->scanner.scan(source));Thread.ofVirtual().start(first);
        await().atMost(Duration.ofSeconds(5)).until(()->!forge.findAll(getRequestedFor(urlEqualTo(path))).isEmpty());
        FutureTask<Boolean> second=new FutureTask<>(()->scanner.scan(source));Thread.ofVirtual().start(second);
        boolean a=assertDoesNotThrow(()->first.get(15,TimeUnit.SECONDS)),b=assertDoesNotThrow(()->second.get(15,TimeUnit.SECONDS));
        assertNotEquals(a,b,"Exactly one concurrent checkpoint commits");assertEquals(1,store.history(itemId).size());
        assertEquals(0,count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?",source));
    }
}
