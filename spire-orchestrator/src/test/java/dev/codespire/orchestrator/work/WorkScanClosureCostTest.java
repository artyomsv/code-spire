package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.http.usage.ForgeApiSources;
import dev.codespire.worksource.WorkSourceType;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** What a scan sends, and when it stops for its budget or for the limit of the account (artyomsv/code-spire#638). */
@QuarkusTest
class WorkScanClosureCostTest extends WorkScanFixture {
    private static final int SHARE = WorkScanWaits.scanShare(WorkSourceType.GITHUB);

    @Inject WorkScanWaits waits;

    @Test
    void proposalReadsRespectTheFactoryIdentityAndTheRemainingScanShare() throws Exception {
        var registered = sources.get(source).orElseThrow();
        var factory = new dev.codespire.orchestrator.provider.ScmProvider(UUID.randomUUID(), "TEST", "github",
                forge.baseUrl(), "bearer", null, "TEST", "TEST-factory", true, List.of(), "TEST", null,
                dev.codespire.orchestrator.provider.ProviderRole.FACTORY);
        String key = ForgeApiSources.scm(factory.baseUrl(), factory.botAccountId());
        try {
            executeWith("INSERT INTO forge_api_limit(source,resource,limit_value,remaining,used,reset_at,observed_at)"
                    + " VALUES (?,'core',5000,499,4501,now()+interval '20 minutes',now())", key);
            assertFalse(waits.waits(registered));
            assertThrows(WorkScanWaits.Paused.class, () -> waits.proposal(registered, factory));
            assertTrue(waits.waits(registered));
        } finally {
            execute("DELETE FROM forge_api_limit WHERE source=?", key);
        }
        executeWith("UPDATE work_source SET scan_resume_at=NULL,scan_spent=?,scan_spent_since=now() WHERE id=?", SHARE - 1, source);
        waits.proposal(registered, factory);
        assertThrows(WorkScanWaits.Paused.class, () -> waits.proposal(registered, factory));
        assertEquals(SHARE, count("SELECT scan_spent FROM work_source WHERE id=?", source));
    }

    @Test
    void fullPassSharesListedRecoveryAndClosureReadsAcrossPages() throws Exception {
        var first = labelled(61);
        var later = labelled(62);
        var closed = labelled(63);
        lists(first, later, closed, labelled(64), labelled(65));
        assertTrue(scanner.scan(source));
        stop(id(62));
        stop(id(65));
        answers(63, closed.put("state", "closed"));
        listsWithNext(1, first, first);
        forge.stubFor(get(urlEqualTo(list(2))).willReturn(okJson(array(first, later, later).toString())));
        expectFullPass();
        execute("UPDATE work_source SET scan_spent=0 WHERE id=?", source);

        int requests = sent(this::wholePass);

        assertEquals(2 * 2 + 3 * 3 + 2, requests);
        assertEquals(requests, count("SELECT scan_spent FROM work_source WHERE id=?", source));
        for (int number : List.of(61, 62, 65)) {
            assertEquals(2, reads(path(number)));
            assertEquals(1, reads(path(number) + "/timeline?per_page=100&page=1"));
        }
        assertEquals(1, reads(path(63)));
        assertEquals(1, reads(path(64)));
        // The preparation sweep still owns 63. Its unlisted close must survive this full pass.
        assertEquals(1, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id(63)));
        assertEquals(0, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));
    }

    @Test
    void aBlockedTicketAddsOneBudgetedReadToAnEmptyIncrementalPass() throws Exception {
        var target = labelled(61);
        lists(target, labelled(62), labelled(63), labelled(64), labelled(65), labelled(66));
        assertTrue(scanner.scan(source));
        answers(61, target.put("state", "closed"));
        listsChanged(target);
        assertTrue(scanner.scan(source));
        assertEquals(1, count("SELECT count(*) FROM work_closure_recheck WHERE source_id=?", source));

        listsChanged();
        execute("UPDATE work_source SET scan_spent=0 WHERE id=?", source);
        int requests = sent(this::wholePass);
        assertEquals(2 + 1 + 1 + WorkTitleRecheck.TICKETS_PER_PASS, requests);
        assertEquals(requests, count("SELECT scan_spent FROM work_source WHERE id=?", source));
        assertEquals(1, reads(path(61)));
        assertEquals(WorkTitleRecheck.TICKETS_PER_PASS,
                java.util.stream.IntStream.rangeClosed(62, 66).map(number -> reads(path(number))).sum());
        assertTrue(forge.findAll(getRequestedFor(urlPathMatching(".*/timeline"))).isEmpty());
    }

    @Test
    void emptyFullListResumesItsBacklogAcrossBudgetAndSweepBoundaries() throws Exception {
        lists(java.util.stream.IntStream.rangeClosed(61, 72).mapToObj(this::labelled).toArray(ObjectNode[]::new));
        assertTrue(scanner.scan(source));
        assertTrue(scanner.scan(source));
        lists();
        expectFullPass();
        executeWith("UPDATE work_source SET scan_spent=?,scan_spent_since=now() WHERE id=?", SHARE - 3, source);
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertNull(time("scan_full_at"));
        assertEquals(11, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND closure_only", source));
        assertFalse(scanner.scan(source));
        assertEquals(3, forge.getAllServeEvents().size());
        execute("UPDATE work_source SET scan_resume_at=NULL,scan_spent_since=now()-interval '6 minutes' WHERE id=?", source);

        assertTrue(scanner.scan(source));
        assertNull(time("scan_full_at"));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertTrue(scanner.scan(source));
        assertNotNull(time("scan_full_at"));
        assertEquals(11, count("SELECT scan_spent FROM work_source WHERE id=?", source));
        assertEquals(14, forge.getAllServeEvents().size());
        for (int number = 61; number <= 72; number++) assertEquals(1, reads(path(number)));
    }

    @Test
    void changesReadOnlyListedClosuresBesidesTheBoundedTitleRound() throws Exception {
        ObjectNode changed = labelled(61);
        lists(changed, labelled(62), labelled(63), labelled(64), labelled(65), labelled(66));
        assertTrue(scanner.scan(source));
        stop(id(61)); // Also in the recovery subset. Read it only once.
        changed.put("state", "closed").putArray("labels");
        answers(61, changed);
        ObjectNode unrelated = labelled(67).put("state", "closed");
        answers(67, unrelated);
        listsChanged(changed, unrelated);
        execute("UPDATE work_source SET scan_spent=0 WHERE id=?", source);

        int sent = sent(this::wholePass);

        assertEquals(2 + 2 + 1 + WorkTitleRecheck.TICKETS_PER_PASS, sent);
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_spent=?", source, sent));
        assertEquals(1, reads(path(61)));
        assertEquals(1, reads(path(67)));
        assertEquals("ticket_closed_externally", store.load(id(61)).reason());
        assertNull(store.load(id(67)));
        assertEquals(WorkTitleRecheck.TICKETS_PER_PASS,
                java.util.stream.IntStream.rangeClosed(62, 66).map(number -> reads(path(number))).sum());
        assertTrue(forge.findAll(getRequestedFor(urlPathMatching(".*/timeline"))).isEmpty());
    }

    private int sent(Runnable pass) {
        forge.resetRequests();
        pass.run();
        return forge.getAllServeEvents().size();
    }

    private void wholePass() {
        do { assertTrue(scanner.scan(source)); } while (sources.get(source).orElseThrow().cursor() != null);
    }
}
