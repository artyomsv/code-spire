package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkSourceScannerTest extends WorkFixture {
    private String list(int page) {
        return "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=" + page;
    }

    /** A full pass over a list of this one ticket, and how often the ticket itself was read. */
    private void scanAndCount(ObjectNode listed, int observations) throws Exception {
        forge.stubFor(get(urlEqualTo(list(1))).willReturn(okJson(mapper.createArrayNode().add(listed).toString())));
        expectFullPass();
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertNull(sources.get(source).orElseThrow().cursor());
        assertEquals(1, forge.findAll(getRequestedFor(urlEqualTo(list(1)))).size());
        assertEquals(2 * observations, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertEquals(observations, forge.findAll(getRequestedFor(urlPathEqualTo(path + "/timeline"))).size());
    }

    /** The forge answers this ticket without a label from now on. */
    private ObjectNode unlabelled() {
        var idle = ticket();
        idle.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(idle.toString())));
        return idle;
    }

    private void assertNoItem() throws Exception {
        assertNull(store.load(itemId));
        assertEquals(0, count("SELECT count(*) FROM work_item WHERE source_id=?", source));
        assertEquals(0, count("SELECT count(*) FROM work_item_delivery WHERE work_item_id=?", itemId));
    }

    @Test void aTicketWithNoMappedLabelIsNeitherReadNorGivenAnItem() throws Exception {
        var idle = unlabelled();
        scanAndCount(idle, 0);
        idle.withArray("labels").addObject().put("name", "TEST-unmapped");
        scanAndCount(idle, 0);
        assertNoItem();
    }

    @Test void aNewMappingMakesItsLabelWorthARead() throws Exception {
        var listed = unlabelled();
        listed.withArray("labels").addObject().put("name", "TEST-new");
        scanAndCount(listed, 0);
        var pin = new WorkPolicyRegistry.Pin(profile, 1);
        policies.save(repository, new WorkPolicyRegistry.Input(policies.get(repository).revision(), pin,
                java.util.Map.of("TEST-new", pin)));
        scanAndCount(listed, 1);
        assertNoItem(); // The ticket itself does not carry it.
    }

    @Test void labelsThatTheListDoesNotStateAreReadAndSelectNothing() throws Exception {
        var idle = unlabelled();
        var missing = idle.deepCopy();
        missing.remove("labels");
        scanAndCount(missing, 1);
        var malformed = idle.deepCopy();
        malformed.putArray("labels").addObject().put("name", 42);
        scanAndCount(malformed, 1);
        scanAndCount(ticket(), 1); // A list hint cannot admit an item.
        assertNoItem();
    }

    @Test void aLabelOfAnUnlistedPersonIsReadEveryTimeAndSelectsNothing() throws Exception {
        audit("900456");
        scanAndCount(ticket(), 1);
        scanAndCount(ticket(), 1);
        assertEquals("actor_not_allowed", store.load(itemId).policy().ignored().getFirst().reason());
    }

    /** The list shows no label, and the item is why the ticket is read. */
    @Test void aRemovedFactoryLabelIsSeenOnAnItemThatIsKnown() throws Exception {
        intake.accept(signed("900123"));
        assertEquals(profile, store.load(itemId).policy().selected().id());
        scanAndCount(unlabelled(), 1);
        assertNull(store.load(itemId).policy().selected());
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND NOT left_out", itemId));
    }

    @Test void aSkippedPageStillReachesALabelledTicketOnTheNextPage() throws Exception {
        var idle = unlabelled();
        forge.stubFor(get(urlEqualTo(list(1))).willReturn(okJson(mapper.createArrayNode().add(idle).toString())
                .withHeader("Link", "<" + forge.baseUrl() + list(2) + ">; rel=\"next\"")));
        var later = ticket().put("id", 50002).put("number", 43)
                .put("html_url", forge.baseUrl() + "/" + scope + "/issues/43");
        String destination = "/repos/" + scope + "/issues/43";
        forge.stubFor(get(urlEqualTo(list(2))).willReturn(okJson(mapper.createArrayNode().add(later).toString())));
        forge.stubFor(get(urlEqualTo(destination)).willReturn(okJson(later.toString())));
        forge.stubFor(get(urlEqualTo(destination + "/timeline?per_page=100&page=1")).willReturn(okJson("[]")));
        var registered = sources.get(source).orElseThrow();
        var ref = new WorkIssueRef(issue.ref().type(), issue.ref().origin(), "10001", "50002");
        String id = WorkItemIds.of(registered.scm(), registered.forgeOrigin(), registered.repository(), ref);
        extraItems.add(id);

        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_cursor='2' AND scan_requested AND scan_batch IS NULL", source));
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id));
        assertNull(sources.get(source).orElseThrow().cursor());
        assertEquals(0, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertEquals(1, forge.findAll(getRequestedFor(urlEqualTo(list(2)))).size());
        assertEquals(2, forge.findAll(getRequestedFor(urlEqualTo(destination))).size());
    }

    @Test void changedLocationOfTheSameIdentityIsRead() throws Exception {
        intake.accept(signed("900123"));
        var moved = ticket().put("number", 43).put("html_url", forge.baseUrl() + "/" + scope + "/issues/43");
        String destination = "/repos/" + scope + "/issues/43";
        forge.stubFor(get(urlEqualTo(destination)).willReturn(okJson(moved.toString())));
        forge.stubFor(get(urlEqualTo(destination + "/timeline?per_page=100&page=1")).willReturn(okJson("[]")));
        scanAndCount(moved, 0);
        assertEquals(2, forge.findAll(getRequestedFor(urlEqualTo(destination))).size());
        assertEquals(1, forge.findAll(getRequestedFor(urlPathEqualTo(destination + "/timeline"))).size());
        assertEquals("43", store.load(itemId).issue().issueKey());
    }

    FutureTask<Boolean> delayedEmptyPage() {
        String candidates = "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=1";
        forge.stubFor(get(urlEqualTo(candidates)).willReturn(okJson("[]").withFixedDelay(3000)
                .withHeader("Link", "<" + forge.baseUrl() + candidates.replace("&page=1", "&page=2") + ">; rel=\"next\"")));
        FutureTask<Boolean> scan = new FutureTask<>(() -> scanner.scan(source));
        Thread.ofVirtual().start(scan);
        await().atMost(Duration.ofSeconds(5)).until(() -> !forge.findAll(getRequestedFor(urlEqualTo(candidates))).isEmpty());
        return scan;
    }

    @Test void anEmptyPageCannotCommitAfterSourceAuthorityChanges() throws Exception {
        FutureTask<Boolean> scan = delayedEmptyPage();
        execute("UPDATE work_source SET revision=revision+1 WHERE id=?", source);
        assertFalse(scan.get(10, TimeUnit.SECONDS));
        assertNull(sources.get(source).orElseThrow().cursor());
    }

    @Test void anEmptyPageCannotOverwriteAnotherCommittedCursor() throws Exception {
        FutureTask<Boolean> scan = delayedEmptyPage();
        execute("UPDATE work_source SET scan_cursor='2' WHERE id=?", source);
        assertFalse(scan.get(10, TimeUnit.SECONDS));
        assertEquals("2", sources.get(source).orElseThrow().cursor());
    }

    @Test void anEmptyPageCannotCommitAfterPolicyChanges() throws Exception {
        FutureTask<Boolean> scan = delayedEmptyPage();
        execute("UPDATE work_repository_policy SET revision=revision+1 WHERE repository_id=?", repository);
        assertFalse(scan.get(10, TimeUnit.SECONDS));
        assertNull(sources.get(source).orElseThrow().cursor());
    }
    @Test void anEmptyPageCannotCommitAfterDisablement() throws Exception {
        FutureTask<Boolean> scan=delayedEmptyPage();execute("UPDATE work_source SET enabled=false WHERE id=?",source);
        assertFalse(scan.get(10,TimeUnit.SECONDS));assertNull(sources.get(source).orElseThrow().cursor());
    }

    @Test void unavailableCandidatesPreserveTheCursorAndRecordHealth() {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/issues")).willReturn(aResponse().withStatus(403)));
        assertFalse(scanner.scan(source));
        assertNull(sources.get(source).orElseThrow().cursor());
        assertEquals("scan_unavailable", sources.get(source).orElseThrow().health());
    }
}
