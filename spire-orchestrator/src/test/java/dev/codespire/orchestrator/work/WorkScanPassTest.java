package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.worksource.WorkSourceType;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** What one pass lists, when its time moves on, and that nothing it skipped is lost (artyomsv/code-spire#638). */
@QuarkusTest
class WorkScanPassTest extends WorkTicketClosureFixture {
    @Test
    void unlistedTicketKeepsItsDecisionThroughAWaitAndFailedReads() throws Exception {
        var waiting = plan("waiting_approval", "approval_required");
        lists();
        forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "1200")));
        forge.resetRequests();

        assertFalse(scanner.scan(source));
        assertFalse(scanner.scan(source));
        assertEquals(1, reads(path));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND closure_only AND failures=0", source));
        execute("UPDATE work_source SET scan_resume_at=NULL WHERE id=?", source);
        forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(503)));
        for (int attempt = 0; attempt < 3; attempt++) assertFalse(scanner.scan(source));
        assertEquals(4, reads(path));
        assertEquals(1, reads(list(1)));
        assertEquals(waiting, store.load(itemId));
        assertNull(time("scan_watermark"));
        assertNull(time("scan_full_at"));

        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("state", "closed").toString())));
        assertTrue(scanner.scan(source));
        assertEquals(5, reads(path));
        assertEquals(2, reads(list(1)));
        assertNotNull(time("scan_full_at"));
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        assertEquals("SUPERSEDED", selections.gateFromHistory(itemId, waiting.gate().id()).state());
    }

    @Test
    void deniedUnlistedReadHidesTheTitleAndChargesTheAccessProbe() throws Exception {
        var prior = plan("awaiting_input", "plan_invalid");
        lists();
        forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(404)));
        forge.resetRequests();

        assertTrue(scanner.scan(source));

        assertEquals(1, reads(path));
        assertEquals(1, reads(list(1)));
        assertEquals(1, reads(PROBE_LIST));
        assertEquals(4, forge.getAllServeEvents().size());
        assertEquals(4, count("SELECT scan_spent FROM work_source WHERE id=?", source));
        assertEquals(prior, store.load(itemId));
        try (var c = dataSource.getConnection()) {
            assertTrue(titles.read(c, java.util.List.of(itemId)).isEmpty());
        }
        assertNull(time("scan_full_at"));
    }

    @Test
    void anotherSourceWithTheSameIssueIdHasIndependentCoverage() throws Exception {
        String slug = "TEST-" + UUID.randomUUID();
        String otherScope = "TEST-work/" + slug;
        String repo = "/repos/" + otherScope;
        UUID otherRepo = repositories.create(new RepositoryInput("github", forge.baseUrl(), "TEST-work", slug,
                true, null, account)).id();
        extraRepositories.add(otherRepo);
        forge.stubFor(get(urlEqualTo(repo)).willReturn(okJson(mapper.createObjectNode().put("id", 20002)
                .put("full_name", otherScope).put("html_url", forge.baseUrl() + "/" + otherScope).toString())));
        UUID other = administration.create(new WorkSourceAdministration.Input(slug, WorkSourceType.GITHUB,
                forge.baseUrl(), otherScope, otherRepo, account, true)).id();
        var pin = new WorkPolicyRegistry.Pin(profile, 1);
        policies.save(otherRepo, new WorkPolicyRegistry.Input(0, pin, java.util.Map.of(LABEL, pin)));
        var closed = ticket().put("repository_url", forge.baseUrl() + repo)
                .put("html_url", forge.baseUrl() + "/" + otherScope + "/issues/42").put("state", "closed");
        forge.stubFor(get(urlEqualTo(list(1).replace(scope, otherScope))).willReturn(okJson(array(closed).toString())));
        forge.stubFor(get(urlEqualTo(repo + "/issues/42")).willReturn(okJson(closed.toString())));
        listsWithNext(1, ticket());
        forge.stubFor(get(urlEqualTo(list(2))).willReturn(okJson("[]")));
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertTrue(scanner.scan(other));
        assertEquals(1, reads(repo + "/issues/42"));
        assertEquals(1, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));
        assertTrue(scanner.scan(source));
        assertEquals(2, reads(path));
        assertEquals(0, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));
    }

    @Test
    void theNextPassAsksFromTheStartOfTheLastOneLessTheOverlap() throws Exception {
        lists();
        assertTrue(scanner.scan(source));
        Instant started = time("scan_watermark");
        listsChanged();

        assertTrue(scanner.scan(source));

        String since = forge.findAll(getRequestedFor(urlPathEqualTo("/repos/" + scope + "/issues")).withQueryParam("since", matching(".+")))
                .getFirst().queryParameter("since").firstValue();
        assertEquals(started.minus(Duration.ofMinutes(WorkScanPass.OVERLAP_MINUTES)).truncatedTo(ChronoUnit.SECONDS), Instant.parse(since));
        assertTrue(time("scan_watermark").isAfter(started), "the second pass moves the time on");
    }

    /** A ticket labelled while a pass runs changed after the pass began, so the time may not be later than that. */
    @Test
    void theTimeIsWhenThePassBeganAndOnlyItsLastPageMovesIt() throws Exception {
        forge.stubFor(get(urlEqualTo(list(1))).willReturn(okJson("[]")
                .withHeader("Link", "<" + forge.baseUrl() + list(2) + ">; rel=\"next\"")));
        forge.stubFor(get(urlEqualTo(list(2))).willReturn(aResponse().withStatus(503)));
        assertTrue(scanner.scan(source));
        Instant began = time("scan_pass_started_at");
        assertNotNull(began);
        assertFalse(scanner.scan(source));
        assertNull(time("scan_watermark"), "a pass that stopped part way moves nothing");

        forge.stubFor(get(urlEqualTo(list(2))).willReturn(okJson("[]")));
        assertTrue(scanner.scan(source));

        assertEquals(began, time("scan_watermark"));
        assertEquals(began, time("scan_full_at"));
        assertNull(time("scan_pass_started_at"));
    }

    @Test
    void damagedRetirementHistoryYieldsToTheNextCandidate() throws Exception {
        ObjectNode first = labelled(61);
        lists(first);
        assertTrue(scanner.scan(source));
        execute("UPDATE event_log SET payload=decode('00','hex') WHERE stream_id=?", id(61));
        listsChanged(first, labelled(62));

        assertThrows(RuntimeException.class, () -> scanner.scan(source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND failures=1", source));
        assertThrows(RuntimeException.class, () -> scanner.scan(source));
        assertNotNull(store.load(id(62)));
    }

    @Test
    void aTicketThatCannotBeReadHoldsTheTimeAndNotTheOtherTickets() throws Exception {
        ObjectNode broken = labelled(61);
        lists(broken, labelled(62));
        forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(500)));

        assertFalse(scanner.scan(source));
        assertNull(store.load(id(62)));
        assertFalse(scanner.scan(source), "the ticket behind it is read, then it fails again");
        assertNotNull(store.load(id(62)));
        assertFalse(scanner.scan(source), "its third failure ends its place in this pass");
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertNull(time("scan_watermark"), "a pass that left a ticket out is not complete");

        answers(61, broken);
        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id(61)), "the next pass lists it again");
        assertNotNull(time("scan_watermark"));
    }

    /** Without the audit nobody knows who applied the label, and the ticket will not change again by itself. */
    @Test
    void anAuditThatDidNotAnswerHoldsTheTime() throws Exception {
        lists(labelled(61));
        forge.stubFor(get(urlEqualTo(path(61) + "/timeline?per_page=100&page=1")).willReturn(aResponse().withStatus(503)));
        assertTrue(scanner.scan(source));
        assertNull(store.load(id(61)).policy().selected());
        assertNull(time("scan_watermark"));

        labelled(61);
        assertTrue(scanner.scan(source));
        assertEquals(profile, store.load(id(61)).policy().selected().id());
    }

    @Test
    void anotherPolicyIsFollowedByAFullPass() throws Exception {
        lists();
        assertTrue(scanner.scan(source));
        execute("UPDATE work_repository_policy SET revision=revision+1 WHERE repository_id=?", repository);
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(list(1)));
    }

    @Test
    void anotherAllowlistIsFollowedByAFullPass() throws Exception {
        lists();
        assertTrue(scanner.scan(source));
        allowAnotherActor();
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(list(1)));
    }

    @Test
    void aFullPassComesBackAfterSixHours() throws Exception {
        lists();
        listsChanged();
        assertTrue(scanner.scan(source));
        execute("UPDATE work_source SET scan_full_at=now()-interval '5 hours 50 minutes' WHERE id=?", source);
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(0, reads(list(1)));
        execute("UPDATE work_source SET scan_full_at=now()-interval '6 hours 1 minute' WHERE id=?", source);
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(list(1)));
    }

    /** The running pass may have read its first pages before the person asked. */
    @Test
    void aRequestDuringAFullPassIsFollowedByAnotherOne() throws Exception {
        listsWithNext(1);
        forge.stubFor(get(urlEqualTo(list(2))).willReturn(okJson("[]")));
        assertTrue(scanner.scan(source));
        scanner.request(source);
        assertTrue(scanner.scan(source));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_cursor IS NULL AND scan_requested", source));

        lists();
        listsChanged();
        forge.resetRequests();
        assertTrue(scanner.scan(source));

        assertEquals(1, reads(list(1)), "a full pass, and not one for changes");
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_full_requested_at IS NULL AND NOT scan_requested", source));
    }

    /** A ticket that can never be read must not make the source read its whole list every 30 seconds. */
    @Test
    void aRequestedPassThatIsNotCompleteIsNotRepeatedAtOnce() throws Exception {
        lists(labelled(61));
        forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(500)));
        scanner.request(source);
        for (int failure = 0; failure < 3; failure++) assertFalse(scanner.scan(source));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_cursor IS NULL AND NOT scan_requested"
                + " AND scan_full_requested_at IS NOT NULL", source), "the usual next pass is a full one");
    }

    /** The name of the repository belongs to another project between two pages: its tickets must not be listed as ours. */
    @Test
    void everyPageChecksThatTheNameIsStillTheSameProject() throws Exception {
        listsWithNext(1);
        forge.stubFor(get(urlEqualTo(list(2))).willReturn(okJson("[]")));
        assertTrue(scanner.scan(source));
        forge.stubFor(get(urlEqualTo("/repos/" + scope)).willReturn(okJson(mapper.createObjectNode().put("id", 20002)
                .put("full_name", scope).put("html_url", forge.baseUrl() + "/" + scope).toString())));

        assertFalse(scanner.scan(source));

        assertEquals(0, reads(list(2)));
        assertEquals("2", sources.get(source).orElseThrow().cursor());
    }

    /** Reading it again ends at the same page, so it would hold the time for good. */
    @Test
    void aHistoryThatIsTooLongHoldsNothing() throws Exception {
        lists(labelled(61));
        String timeline = path(61) + "/timeline?per_page=100&page=";
        for (int page = 1; page <= 20; page++)
            forge.stubFor(get(urlEqualTo(timeline + page)).willReturn(okJson("[]")
                    .withHeader("Link", "<" + forge.baseUrl() + timeline + (page + 1) + ">; rel=\"next\"")));

        assertTrue(scanner.scan(source));

        assertNull(store.load(id(61)).policy().selected());
        assertNotNull(time("scan_watermark"));
        assertEquals("healthy", sources.get(source).orElseThrow().health());
    }
}
