package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.worksource.LabelEvent;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Each route starts with two unlabelled tickets, a complete two-page scan of them, and no item. */
@QuarkusTest
class GitHubIdleAdmissionIT extends WorkPolicyFixture {
    enum Evidence { ALLOWED, DISALLOWED, MISSING_ACTOR, STALE_LABEL, WRONG_ID, MAPPING_REMOVED }

    private enum Reads { SKIP, VERIFY }

    private String list;
    private String firstPath;
    private WorkPolicyRegistry.Pin pin;

    @BeforeEach void discoverIdle() throws Exception {
        var modes = automatic();
        modes.put(WorkPolicy.Phase.SPEC, "approve");
        requested = profile("idle-admission", 1_000_000_102, modes);
        pin = new WorkPolicyRegistry.Pin(requested.id(), 1);
        policies.save(repository, new WorkPolicyRegistry.Input(1, pin, Map.of(LABEL, pin)));

        list = "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=";
        firstPath = "/repos/" + scope + "/issues/41";
        var first = unlabelled().put("id", 50000).put("number", 41)
                .put("html_url", forge.baseUrl() + "/" + scope + "/issues/41");
        var registered = sources.get(source).orElseThrow();
        var ref = new WorkIssueRef(registered.type(), registered.origin(), registered.projectId(), "50000");
        extraItems.add(WorkItemIds.of(registered.scm(), registered.forgeOrigin(), registered.repository(), ref));
        forge.stubFor(get(urlEqualTo(list + 1)).willReturn(okJson(mapper.createArrayNode().add(first).toString())
                .withHeader("Link", "<" + forge.baseUrl() + list + "2>; rel=\"next\"")));
        forge.stubFor(get(urlEqualTo(firstPath)).willReturn(okJson(first.toString())));
        for (String url : new String[]{firstPath, path}) {
            forge.stubFor(get(urlEqualTo(url + "/timeline?per_page=100&page=1")).willReturn(okJson("[]")));
        }
        listTarget(unlabelled());
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(unlabelled().toString())));
        scan(Reads.SKIP, Reads.SKIP);
        assertNoItem();
    }

    private ObjectNode unlabelled() {
        var issue = ticket();
        issue.putArray("labels");
        return issue;
    }

    private void listTarget(ObjectNode issue) {
        forge.stubFor(get(urlEqualTo(list + 2)).willReturn(okJson(mapper.createArrayNode().add(issue).toString())));
    }

    private void change(Evidence evidence) {
        listTarget(ticket());
        var current = evidence == Evidence.STALE_LABEL ? unlabelled() : ticket();
        if (evidence == Evidence.WRONG_ID) current.put("id", 59999);
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(current.toString())));
        audit(switch (evidence) {
            case DISALLOWED -> "900456";
            case MISSING_ACTOR -> null;
            default -> "900123";
        });
        if (evidence == Evidence.MAPPING_REMOVED) {
            policies.save(repository, new WorkPolicyRegistry.Input(policies.get(repository).revision(), pin, Map.of()));
        }
    }

    @ParameterizedTest @EnumSource(Evidence.class)
    void signedDeliveryBeforeAnyFurtherScan(Evidence evidence) throws Exception {
        change(evidence);
        var delivery = signed(evidence == Evidence.DISALLOWED ? "900456" : "900123");
        for (int attempt = 0; attempt < 2; attempt++) {
            forge.resetRequests();
            var result = intake.accept(delivery);
            assertEquals(0, reads(list + 1) + reads(list + 2));
            if (evidence == Evidence.WRONG_ID) {
                assertNull(result);
                assertReads(path, 1, 0);
            } else {
                assertEquals(itemId, result);
                assertReads(path, 2, 1);
            }
            assertDecision(evidence);
        }
        assertEquals(createsItem(evidence) ? 1 : 0, webhookReceipts());
        if (evidence != Evidence.WRONG_ID) {
            scan(Reads.SKIP, targetReads(evidence));
            assertDecision(evidence);
        }
    }

    @ParameterizedTest @EnumSource(Evidence.class)
    void laterPageRecoversWithoutDelivery(Evidence evidence) throws Exception {
        change(evidence);
        if (evidence == Evidence.WRONG_ID) {
            expectFullPass();
            forge.resetRequests();
            assertTrue(scanner.scan(source));
            assertReads(firstPath, 0, 0);
            // A failed observation must leave the second page staged for retry.
            for (int attempt = 0; attempt < 2; attempt++) {
                assertFalse(scanner.scan(source));
                assertReads(path, 1, 0);
                assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
                assertDecision(evidence);
                forge.resetRequests();
            }
        } else {
            for (int pass = 0; pass < 2; pass++) {
                scan(Reads.SKIP, targetReads(evidence));
                assertDecision(evidence);
            }
        }
        assertEquals(0, webhookReceipts());
    }

    /** Only a mapped label that the ticket itself carries makes an item, whether or not its applier may select. */
    private static boolean createsItem(Evidence evidence) {
        return evidence == Evidence.ALLOWED || evidence == Evidence.DISALLOWED || evidence == Evidence.MISSING_ACTOR;
    }

    /** The list decides: it shows the label in every case, and only a mapped one is worth a read. */
    private static Reads targetReads(Evidence evidence) {
        return evidence == Evidence.MAPPING_REMOVED ? Reads.SKIP : Reads.VERIFY;
    }

    private long webhookReceipts() throws Exception {
        return count("SELECT count(*) FROM work_item_delivery WHERE work_item_id=? AND delivery_id NOT LIKE 'scan-%'", itemId);
    }

    private void scan(Reads first, Reads target) throws Exception {
        expectFullPass();
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(list + 1));
        assertEquals(1, reads(list + 2));
        assertReads(firstPath, first == Reads.VERIFY ? 2 : 0, first == Reads.VERIFY ? 1 : 0);
        assertReads(path, target == Reads.VERIFY ? 2 : 0, target == Reads.VERIFY ? 1 : 0);
        assertNull(sources.get(source).orElseThrow().cursor());
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
    }

    private int reads(String url) {
        return forge.findAll(getRequestedFor(urlEqualTo(url))).size();
    }

    private void assertReads(String url, int issues, int timeline) {
        assertEquals(issues, reads(url), "issue reads");
        assertEquals(timeline, forge.findAll(getRequestedFor(urlPathEqualTo(url + "/timeline"))).size(), "audit reads");
        assertTrue(forge.findAllUnmatchedRequests().isEmpty());
    }

    private void assertNoItem() throws Exception {
        assertNull(store.load(itemId));
        assertEquals(0, webhookReceipts());
        assertEffects(0, 0);
    }

    private void assertDecision(Evidence evidence) throws Exception {
        if (!createsItem(evidence)) {
            assertNoItem();
            return;
        }
        var item = store.load(itemId);
        assertEquals(policies.get(repository).revision(), item.policyRevision());
        if (evidence == Evidence.ALLOWED) {
            assertEquals(requested.id(), item.admittedProfile().id());
            assertEquals("waiting_approval", item.workflowStatus());
            assertEquals("spec", item.gate().phase());
            var applied = item.policy().applied().getFirst();
            assertEquals("900123", applied.actorId());
            assertEquals(LabelEvent.Origin.AUDIT_TRAIL, applied.origin());
            assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND id=? AND state='OPEN'",
                    itemId, item.gate().id()));
            assertEffects(1, 1);
        } else {
            assertEquals("not_eligible", item.workflowStatus());
            assertNull(item.admittedProfile());
            assertNull(item.policy().selected());
            assertEquals(evidence == Evidence.DISALLOWED ? "actor_not_allowed" : "actor_id_missing",
                    item.policy().ignored().getFirst().reason());
            assertEffects(1, 0);
        }
    }

    private void assertEffects(int events, int gates) throws Exception {
        assertEquals(events == 0 ? 0 : 1, count("SELECT count(*) FROM work_item WHERE source_id=?", source));
        var history = store.history(itemId);
        assertEquals(events, history.size());
        assertEquals(gates, history.stream().map(e -> (WorkItemEvent) e.payload())
                .filter(item -> "GATE_OPENED".equals(item.milestone())).count());
        assertEquals(events, count("SELECT count(*) FROM work_item_outbox WHERE work_item_id=? AND effect_type='WORK_EVENT'", itemId));
        assertEquals(events, count("SELECT count(*) FROM work_item_outbox WHERE work_item_id=?", itemId));
        assertEquals(gates, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=?", itemId));
        assertEquals(0, count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=?", itemId));
        assertEquals(0, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", itemId));
        assertEquals(0, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=?", itemId));
        assertEquals(0, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=?", itemId));
        assertEquals(0, count("SELECT count(*) FROM factory_run WHERE work_item_id=?", itemId));
    }
}
