package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import dev.codespire.orchestrator.factory.BuildDefaults;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A forge read that does not answer while an item is prepared or its draft starts (artyomsv/code-spire#638). */
@QuarkusTest
@TestSecurity(user = "TEST-prepared-admin", roles = "spire-admin")
class WorkUnansweredReadsIT extends WorkPreparedFixture {
    @Inject WorkPreparationSweep sweep;
    @Inject WorkDraftSweep draftSweep;
    @Inject BuildDefaults defaults;
    @Inject WorkSourceEffects effects;

    @BeforeEach
    void buildSetup() {
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main"))
                .willReturn(okJson("{\"name\":\"main\",\"commit\":{\"sha\":\"" + "d".repeat(40) + "\"}}")));
        defaults.save(repository, new BuildDefaults.Input(0, "main", "codex", model), "TEST-prepared-admin");
    }

    private void generated() {
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                List.of(), null, BuildDefaults.GENERATED), "TEST-prepared-admin");
    }

    private int tries(String id) { return resource.get(id).preparationHealth().attempts(); }

    private String reason(String id) { return resource.get(id).preparationHealth().reason(); }

    private void dueNow(String id) throws Exception {
        execute("UPDATE work_item_preparation_attempt SET retry_after=now()-interval '1 second' WHERE work_item_id=?", id);
    }

    private void assertDueInMinutes(String id, int earliest, int latest) throws Exception {
        assertEquals(1, count("SELECT count(*) FROM work_item_preparation_attempt WHERE work_item_id=? AND retry_after BETWEEN"
                + " now()+interval '" + earliest + " minutes' AND now()+interval '" + latest + " minutes'", id));
    }

    /** The item of artyomsv/code-spire#638: "tried 3 times" while the account had no request left for an hour. */
    @Test
    void aRateLimitWaitsForTheResetAndIsNotATryUpToABound() throws Exception {
        String id = admit("assisted", 140);
        StubMapping limited = forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/140"))
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "600")));
        for (int wait = 0; wait < WorkRateWait.MAX_WAITS; wait++) {
            sweep.sweep();
            assertEquals("tracker_rate_limited", reason(id));
            assertEquals(0, tries(id));
            assertDueInMinutes(id, 9, 11);
            dueNow(id);
        }
        sweep.sweep();
        assertEquals(1, tries(id), "a limit that never ends is a failure like any other");
        assertDueInMinutes(id, 9, 11);

        forge.removeStub(limited);
        dueNow(id);
        sweep.sweep();
        assertNotNull(store.load(id).preparation());
    }

    @Test
    void aRateLimitedBranchHeadWaitsToo() throws Exception {
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main"))
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "600")));
        String id = admit("assisted", 141);
        sweep.sweep();
        assertEquals("tracker_rate_limited", reason(id));
        assertEquals(0, tries(id));
    }

    /** The counted try has the branch head's own reason, and it must not start the waits again. */
    @Test
    void aBranchHeadThatStaysRateLimitedGetsNoMoreWaits() throws Exception {
        StubMapping limited = forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main"))
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "600")));
        String id = admit("assisted", 142);
        for (int wait = 0; wait < WorkRateWait.MAX_WAITS; wait++) {
            sweep.sweep();
            assertEquals(0, tries(id));
            dueNow(id);
        }
        for (int attempt = 1; attempt <= 2; attempt++) {
            sweep.sweep();
            assertEquals("branch_head_unconfirmed", reason(id));
            assertEquals(attempt, tries(id));
            assertDueInMinutes(id, 9, 11);
            dueNow(id);
        }
        execute("UPDATE work_item_preparation_attempt SET attempts=10 WHERE work_item_id=?", id);
        sweep.sweep();
        assertDueInMinutes(id, 29, 31);
        dueNow(id);
        assertEquals(1, count("SELECT count(*) FROM work_item_preparation_attempt WHERE work_item_id=? AND waits=" + WorkRateWait.MAX_WAITS, id));

        forge.removeStub(limited);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main")).willReturn(aResponse().withStatus(500)));
        sweep.sweep();
        assertEquals(1, count("SELECT count(*) FROM work_item_preparation_attempt WHERE work_item_id=? AND waits=0", id),
                "a failure that no rate limit caused ends the row of waits");
    }

    /** GitHub's usual refusal: no Retry-After, no request left, and the time when its window ends. */
    @Test
    void aBranchHeadWaitsUntilTheWindowThatTheForgeNames() throws Exception {
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main")).willReturn(aResponse().withStatus(403)
                .withHeader("X-RateLimit-Remaining", "0")
                .withHeader("X-RateLimit-Reset", Long.toString(Instant.now().plusSeconds(1800).getEpochSecond()))));
        String id = admit("assisted", 144);

        sweep.sweep();

        assertEquals("tracker_rate_limited", reason(id));
        assertEquals(1, count("SELECT count(*) FROM work_item_preparation_attempt WHERE work_item_id=?"
                + " AND retry_after BETWEEN now()+interval '25 minutes' AND now()+interval '31 minutes'", id));
    }

    /** The registration reads the ticket once more, after every read of the sweep answered. */
    @Test
    void aRateLimitOnTheRegistrationsOwnReadWaitsToo() throws Exception {
        String id = admit("assisted", 145);
        String timeline = "/repos/" + scope + "/issues/145/timeline?per_page=100&page=1";
        ObjectNode event = mapper.createObjectNode().put("id", 245).put("event", "labeled").put("created_at", "2026-09-14T00:00:00Z");
        event.putObject("label").put("name", "TEST-assisted");
        event.putObject("actor").put("id", 900123);
        forge.stubFor(get(urlEqualTo(timeline)).inScenario("TEST-registration").whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("TEST-limited").willReturn(okJson(mapper.createArrayNode().add(event).toString())));
        forge.stubFor(get(urlEqualTo(timeline)).inScenario("TEST-registration").whenScenarioStateIs("TEST-limited")
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "600")));
        forge.resetRequests();

        assertEquals("tracker_rate_limited", sweep.prepare(id).reason());

        assertEquals(2, forge.findAll(getRequestedFor(urlEqualTo(timeline))).size(), "the sweep and the registration");
        assertNull(store.load(id).preparation());
        assertEquals(0, tries(id));
    }

    /** Prepares an item, and answers how often that read the project: each client that is built does, and the last one is for the texts of the registration. */
    private int projectReadsOfOnePreparation(int number) throws Exception {
        String id = admit("assisted", number);
        forge.resetRequests();
        assertTrue(sweep.prepare(id).prepared());
        return projectReads();
    }

    private int projectReads() { return forge.findAll(getRequestedFor(urlEqualTo("/repos/" + scope))).size(); }

    /** Every read of the project before this one answers. */
    private void limitsProjectRead(int limited) {
        String project = "/repos/" + scope;
        String answer = mapper.createObjectNode().put("id", 10001).put("full_name", scope).put("html_url", forge.baseUrl() + "/" + scope).toString();
        for (int read = 1; read < limited; read++)
            forge.stubFor(get(urlEqualTo(project)).inScenario("TEST-project").whenScenarioStateIs(read == 1 ? Scenario.STARTED : "TEST-" + read)
                    .willSetStateTo("TEST-" + (read + 1)).willReturn(okJson(answer)));
        forge.stubFor(get(urlEqualTo(project)).inScenario("TEST-project").whenScenarioStateIs("TEST-" + limited)
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "600")));
        forge.resetRequests();
    }

    /** The registration builds one more client to read the texts, after its read of the ticket answered. */
    @Test
    void aRateLimitOnTheTextsOfTheRegistrationWaitsToo() throws Exception {
        int texts = projectReadsOfOnePreparation(148);
        String id = admit("assisted", 149);
        limitsProjectRead(texts);

        assertEquals("tracker_rate_limited", sweep.prepare(id).reason());

        assertEquals(texts, projectReads(), "the refused read was the last one");
        assertNull(store.load(id).preparation());
        assertEquals(0, tries(id));
    }

    /** The comment for the ticket is queued without a request, and the outbox that sends it meets the limit alone. */
    @Test
    void aRateLimitAfterTheRegistrationLeavesThePreparedItemAlone() throws Exception {
        int reads = projectReadsOfOnePreparation(146);
        String second = admit("assisted", 147);
        limitsProjectRead(reads + 1);

        assertTrue(sweep.prepare(second).prepared());
        assertEquals(reads, projectReads(), "nothing is read after the registration");
        assertFalse(effects.dispatch(queuedComment(second)));

        assertEquals(reads + 1, projectReads(), "the refused read was reached");
        assertNotNull(store.load(second).preparation());
        assertNull(resource.get(second).preparationHealth(), "a prepared item has nothing to report");
    }

    private UUID queuedComment(String id) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT effect_id FROM work_tracker_outbox WHERE work_item_id=?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "the comment is queued");
                return rs.getObject(1, UUID.class);
            }
        }
    }

    @Test
    void aRateLimitedStartOfADraftWaitsAndIsNotATry() throws Exception {
        generated();
        String id = admit("autonomous", 143);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/143")).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "600")));

        draftSweep.sweep();

        assertEquals(0, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=?", id));
        assertEquals(1, count("SELECT count(*) FROM work_item_preparation_attempt WHERE work_item_id=? AND reason='tracker_rate_limited'"
                + " AND attempts=0 AND waits=1 AND retry_after>now()+interval '9 minutes'", id));

        execute("UPDATE work_item_preparation_attempt SET waits=" + WorkRateWait.MAX_WAITS + " WHERE work_item_id=?", id);
        dueNow(id);
        draftSweep.sweep();
        assertEquals(1, tries(id), "the waits are used up");
        assertDueInMinutes(id, 9, 11);
    }

    /** Its ticket does not change, so no list of changes would bring it back from a decision made without its labels. */
    @Test
    void aDraftStartWhoseLabelAuditFailedDecidesNothingAndTriesAgain() throws Exception {
        generated();
        String id = admit("autonomous", 143);
        int before = store.history(id).size();
        StubMapping outage = forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/143/timeline?per_page=100&page=1"))
                .willReturn(aResponse().withStatus(503)));

        draftSweep.sweep();

        assertEquals(before, store.history(id).size());
        assertEquals("specification_to_write", store.load(id).reason());
        assertEquals(1, count("SELECT count(*) FROM work_item_preparation_attempt WHERE work_item_id=? AND reason='tracker_unavailable'"
                + " AND attempts=1", id));

        forge.removeStub(outage);
        dueNow(id);
        draftSweep.sweep();
        assertEquals("phase_started", store.load(id).reason());
    }
}
