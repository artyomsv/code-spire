package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A failed read stopped an item: its ticket is read again until a read answers (artyomsv/code-spire#638). */
@QuarkusTest
class WorkScanStoppedItemsTest extends WorkScanFixture {
    @Test
    void aRecoveryTicketListedLaterKeepsTheListedRetryLimit() throws Exception {
        var ticket = labelled(61);
        lists(ticket);
        assertTrue(scanner.scan(source));
        stop(id(61));
        expectFullPass();
        listsWithNext(1);
        forge.stubFor(get(urlEqualTo(list(2))).willReturn(okJson(array(ticket, ticket).toString())));
        forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(503)));
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertEquals(0, reads(path(61)));
        for (int attempt = 0; attempt < 3; attempt++) assertFalse(scanner.scan(source));
        assertEquals(3, reads(path(61)));
        assertNull(time("scan_full_at"));
        assertEquals(WorkRateWait.REASON, store.load(id(61)).reason());
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
    }

    /** A failed read of the tracker stopped the item. Its ticket did not change, so no list of changes names it. */
    @Test
    void anItemStoppedByAFailedReadIsReadAgainOnAPassForChanges() throws Exception {
        lists(labelled(61));
        listsChanged();
        assertTrue(scanner.scan(source));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(path(61)), "of an unchanged ticket only the title is checked");
        stop(id(61));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(2, reads(path(61)));
    }

    /** The others stopped before it and their tickets can never be read, so neither a bound nor they may keep it waiting. */
    @Test
    void everyStoppedItemIsReadAgainHoweverManyThereAre() throws Exception {
        lists(labelled(61));
        listsChanged();
        assertTrue(scanner.scan(source));
        stop(id(61));
        for (int i = 0; i < 55; i++)
            execute("UPDATE work_item SET updated_at=now()-interval '1 minute' WHERE id=?", copyItem(id(61)));
        Instant before = time("scan_watermark");
        forge.resetRequests();

        do { assertTrue(scanner.scan(source)); }
        while (count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source) > 0);

        assertEquals(2, reads(path(61)));
        assertTrue(time("scan_watermark").isAfter(before));
    }

    @Test
    void aSkippedRecoveryReadAdvancesTheWatermarkAndKeepsTheSourceHealthy() throws Exception {
        lists(labelled(61));
        listsChanged();
        assertTrue(scanner.scan(source));
        stop(id(61));
        forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(404)));
        for (int pass = 0; pass < 2; pass++) {
            Instant before = time("scan_watermark");
            forge.resetRequests();
            assertTrue(scanner.scan(source));
            assertEquals(1, reads(path(61)), "one try on each pass");
            assertEquals("healthy", sources.get(source).orElseThrow().health());
            assertTrue(time("scan_watermark").isAfter(before));
        }
    }

    /** No list names its ticket again, so a decision made without the labels' appliers would stay. */
    @Test
    void aStoppedItemWhoseAuditFailsIsLeftAsItIs() throws Exception {
        lists(labelled(61));
        listsChanged();
        assertTrue(scanner.scan(source));
        stop(id(61));
        forge.stubFor(get(urlEqualTo(path(61) + "/timeline?per_page=100&page=1")).willReturn(aResponse().withStatus(503)));
        int before = store.history(id(61)).size();
        assertTrue(scanner.scan(source));
        assertEquals(before, store.history(id(61)).size());
        assertEquals(profile, store.load(id(61)).policy().selected().id());
    }

    /** A full pass lists the open tickets only, and this one may be closed. The outage may be older than that pass, too. */
    @Test
    void anItemThatStoppedBeforeTheLastFullPassIsReadAgain() throws Exception {
        lists(labelled(61));
        assertTrue(scanner.scan(source));
        stop(id(61));
        execute("UPDATE work_item SET updated_at=now()-interval '13 hours' WHERE id=?", id(61));
        lists();
        listsChanged();
        expectFullPass();
        forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(503)));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(list(1)), "a full pass");
        assertEquals(WorkRateWait.REASON, store.load(id(61)).reason());

        labelled(61);
        assertTrue(scanner.scan(source));

        assertNotEquals(WorkRateWait.REASON, store.load(id(61)).reason());
    }
}
