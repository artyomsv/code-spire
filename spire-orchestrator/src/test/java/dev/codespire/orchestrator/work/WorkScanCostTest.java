package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.http.usage.ForgeApiSources;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.worksource.WorkPage;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkSourceType;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** What a scan sends, and when it stops for its budget or for the limit of the account (artyomsv/code-spire#638). */
@QuarkusTest
class WorkScanCostTest extends WorkScanFixture {
    private static final int SHARE = WorkScanWaits.scanShare(WorkSourceType.GITHUB);
    @Inject WorkScanWaits waits;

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
    void oneClientServesAPageAndItsTickets() throws Exception {
        lists(labelled(61), labelled(62), labelled(63));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(1, reads("/repos/" + scope));
        assertEquals(1 + 1 + 3 * 3, forge.getAllServeEvents().size());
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

    /** The numbers of docs/factory/REQUEST-BASELINE.md: eleven tickets without a factory label, then one with it, on two pages. */
    @Test
    void whatAPassCostsBeforeAndAfter() throws Exception {
        ObjectNode[] plain = new ObjectNode[11];
        for (int i = 0; i < plain.length; i++) {
            int number = 101 + i;
            plain[i] = labelled(number);
            plain[i].putArray("labels");
            answers(number, plain[i]);
            forge.stubFor(get(urlEqualTo(path(number) + "/timeline?per_page=100&page=1")).willReturn(okJson("[]")));
        }
        forge.stubFor(get(urlEqualTo(list(1))).willReturn(okJson(array(plain).toString())
                .withHeader("Link", "<" + forge.baseUrl() + list(2) + ">; rel=\"next\"")));
        forge.stubFor(get(urlEqualTo(list(2))).willReturn(okJson(array(labelled(61)).toString())));
        listsChanged();

        assertEquals(52, sent(() -> passBefore(false)), "before, when every ticket was read");
        assertEquals(8, sent(() -> passBefore(true)), "before, when nothing changed and every idle item was skipped");
        assertEquals(7, sent(this::wholePass), "now, a full pass");
        assertEquals(2 + 2, sent(this::wholePass), "now, when nothing changed: the title of the item is checked too");
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE source_id=?", source));
    }

    private int sent(Runnable pass) {
        forge.resetRequests();
        pass.run();
        return forge.getAllServeEvents().size();
    }

    private void wholePass() {
        do { assertTrue(scanner.scan(source)); } while (sources.get(source).orElseThrow().cursor() != null);
    }

    /** The requests of a pass before this change, sent the way it sent them: a client for each page and for each ticket. */
    private void passBefore(boolean skipsIdle) {
        WorkSourceRegistry.Source registered = sources.get(source).orElseThrow();
        String cursor = null;
        do {
            WorkPage<WorkSource.ListedIssue> page = sources.client(registered).listedIssues(cursor);
            for (WorkSource.ListedIssue ticket : page.items()) {
                if (skipsIdle && !ticket.completeLabels().orElseThrow().contains(LABEL)) continue;
                assertNull(WorkEvidence.collect(() -> sources.client(registered), ticket.issue(), null).failure());
            }
            cursor = page.nextCursor();
        } while (cursor != null);
    }

    @Test
    void anotherAccountDoesNotWaitForTheLimitOfTheOldOne() throws Exception {
        UUID other = UUID.fromString(providers.create(new ProviderInput("TEST-work-account-" + UUID.randomUUID(), "github", forge.baseUrl(),
                "bearer", null, "TEST-other-token", "TEST-other-bot", true, List.of(), "TEST-other-bot", null, "FACTORY")).id());
        String waiting = "SELECT count(*) FROM work_source WHERE id=? AND scan_resume_at>now() AND scan_spent=7";
        try {
            execute("UPDATE work_source SET scan_resume_at=now()+interval '1 hour',scan_spent=7,scan_spent_since=now() WHERE id=?", source);
            administration.edit(source, new WorkSourceAdministration.Edit("TEST-renamed", account, true, revision()));
            assertEquals(1, count(waiting, source), "the same account still waits");

            administration.edit(source, new WorkSourceAdministration.Edit("TEST-renamed", other, true, revision()));

            assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_resume_at IS NULL AND scan_spent=0", source));
        } finally {
            executeWith("UPDATE work_source SET account_id=? WHERE id=?", account, source);
            execute("DELETE FROM scm_provider WHERE id=?", other);
        }
    }

    private long revision() { return sources.get(source).orElseThrow().version().source(); }

    /** Five requests are left of the scan's share: the client, the list and one ticket. The rest goes on later, on the same page. */
    @Test
    void aSpentBudgetPausesTheScanAndTheLastTicketIsStillReached() throws Exception {
        lists(labelled(61), labelled(62), labelled(63));
        executeWith("UPDATE work_source SET scan_spent=?,scan_spent_since=now() WHERE id=?", SHARE - 5, source);
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id(61)));
        assertNull(store.load(id(62)));
        assertEquals(2, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_requested AND scan_resume_at>now()", source));
        int sent = forge.getAllServeEvents().size();
        assertFalse(scanner.scan(source));
        assertEquals(sent, forge.getAllServeEvents().size(), "nothing is sent while the budget is spent");

        execute("UPDATE work_source SET scan_resume_at=now()-interval '1 second',scan_spent_since=now()-interval '6 minutes' WHERE id=?", source);
        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id(63)));
        assertEquals(1, reads(list(1)), "it went on inside the page");
        assertNotNull(time("scan_watermark"));
    }

    /** The bell's own mark. Only the scan asks here; the work of the items goes on. */
    @Test
    void anAccountThatRunsLowPausesTheScanUntilItsReset() throws Exception {
        String account = ForgeApiSources.scm(forge.baseUrl(), "TEST-bot");
        lists(labelled(61));
        try {
            executeWith("INSERT INTO forge_api_limit(source,resource,limit_value,remaining,used,reset_at,observed_at)"
                    + " VALUES (?,'core',5000,499,4501,now()+interval '20 minutes',now())", account);
            forge.resetRequests();
            assertFalse(scanner.scan(source));
            assertEquals(0, forge.getAllServeEvents().size());
            assertEquals(WorkRateWait.REASON, sources.get(source).orElseThrow().health());
            assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_requested"
                    + " AND scan_resume_at BETWEEN now()+interval '19 minutes' AND now()+interval '21 minutes'", source));
            executeWith("UPDATE forge_api_limit SET remaining=500 WHERE source=?", account);
            execute("UPDATE work_source SET scan_resume_at=NULL WHERE id=?", source);
            assertTrue(scanner.scan(source));
        } finally { executeWith("DELETE FROM forge_api_limit WHERE source=?", account); }
    }

    @Test
    void aRateLimitedListWaitsAndKeepsThePass() throws Exception {
        forge.stubFor(get(urlEqualTo(list(1))).willReturn(aResponse().withStatus(403).withHeader("Retry-After", "86400")));
        assertFalse(scanner.scan(source));
        assertEquals(WorkRateWait.REASON, sources.get(source).orElseThrow().health());
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_resume_at BETWEEN now()+interval '60 minutes'"
                + " AND now()+interval '66 minutes'", source), "a wait of a day is not believed");
        assertNull(time("scan_watermark"));
        lists(labelled(61));
        execute("UPDATE work_source SET scan_resume_at=NULL WHERE id=?", source);
        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id(61)));
    }

    /** Listing the page spends the last of the scan's share. */
    @Test
    void aBudgetSpentOnTheListLeavesTheFirstTicketForLater() throws Exception {
        lists(labelled(61));
        executeWith("UPDATE work_source SET scan_spent=?,scan_spent_since=now() WHERE id=?", SHARE - 2, source);

        assertTrue(scanner.scan(source));

        assertEquals(1, reads(list(1)));
        assertEquals(0, reads(path(61)));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
    }

    /** The limit is on the forge's account and not on the row that names it. */
    @Test
    void anotherBotOnTheSameAccountRowDoesNotWait() throws Exception {
        forge.stubFor(get(urlEqualTo(list(1))).willReturn(aResponse().withStatus(403).withHeader("Retry-After", "1800")));
        assertFalse(scanner.scan(source));
        lists();
        assertFalse(scanner.scan(source), "the same bot waits");
        execute("UPDATE scm_provider SET revision=revision+1 WHERE id=?", account);
        assertFalse(scanner.scan(source), "a new name or token of the same bot does not end its limit");

        execute("UPDATE scm_provider SET bot_account_id='TEST-next-bot',revision=revision+1 WHERE id=?", account);
        // A sweep takes one source, and another test may have left some; each one it takes goes behind the others.
        for (int sweep = 0; sweep < 20 && !"healthy".equals(sources.get(source).orElseThrow().health()); sweep++) scanner.sweep();

        assertEquals("healthy", sources.get(source).orElseThrow().health());
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_resume_at IS NULL AND scan_bot='TEST-next-bot'", source));
    }

    /** The refusal answers a request of the bot before. */
    @Test
    void aLimitOfTheBotBeforeIsNotRecorded() throws Exception {
        WorkSourceRegistry.Source read = sources.get(source).orElseThrow();
        execute("UPDATE scm_provider SET bot_account_id='TEST-next-bot',revision=revision+1 WHERE id=?", account);
        waits.rateLimited(read, Instant.now().plusSeconds(1800));
        assertNull(time("scan_resume_at"));
    }
}
