package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class LegacyReviewRefusalIT extends WorkReviewChecksFixture {
    @Inject EncryptionService encryption;
    private String id, run, branch;

    private void incident() throws Exception {
        id = delivered(61);
        reviewedAt(id, HEAD, IntStream.rangeClosed(1, 8).mapToObj(i ->
                new Finding("TEST-file-" + i, null, Severity.BLOCKER, "TEST finding " + i, null)).toArray(Finding[]::new));
        observer.advance(id);
        var fix = dispatchedFix();
        run = fix.runId();
        branch = fix.execution().branch();
        var attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        ObjectNode command = mapper.valueToTree(publications.getLast());
        ((ObjectNode) command.get("permit")).remove(List.of("reviewFix", "parkedAttemptId"));
        byte[] legacy = encryption.encrypt(mapper.writeValueAsBytes(command), "work-delivery-permit:" + attempt);
        String detail = "PUSH_REJECTED: PushRefusedException: the forge refused the push: refs/heads/" + branch
                + ": REJECTED_OTHER_REASON (fatal error in commit_refs_rules TEST-secret-token)";
        saga.on(new RunResult.RunFailed(run, "PUBLISHER_FAILED", detail, true, Map.of("INPUT", 7L), List.of()));
        // The old delivery coordinator wrote a refusal, then decide appended the stopped hand-off.
        transitions.underLock(id, (c, history, item) -> {
            try (var ps = c.prepareStatement("""
                    UPDATE work_delivery_effect SET permit=?,state='refused',reason='publication_failed'
                     WHERE attempt_id=? AND state='publishing'
                    """)) {
                ps.setBytes(1, legacy);
                ps.setObject(2, attempt);
                assertEquals(1, ps.executeUpdate());
            }
            var refused = WorkItemLifecycle.state(item, "stopped", "publication_failed", "WORK_ITEM_REFUSED",
                    item.gate(), item.progress().reserve(false));
            transitions.decide(c, new WorkItemTransitions.Decision(history, refused, "delivery-refused:" + attempt));
            return null;
        });
        handedAtReview(id, "review_fix_stopped", HEAD);
        assertEquals("WORKER_FAILED", runs.find(run).orElseThrow().failureCause());
        assertEquals("8", batchColumn(id, 1, "target_count"));
        assertNull(fixResource.get(id).pushAgain());
    }

    private void remote(String head) {
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/.*")).willReturn(okJson(
                "{\"name\":\"" + branch + "\",\"commit\":{\"sha\":\"" + head + "\"}}")));
    }

    @Test void upgradedHandOffRechecksOnceWithoutTheOldBuild() throws Exception {
        incident();
        upgrade();
        saveCeiling("autonomous");
        observedAgain(id);
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
        // Restart the readers with only durable evidence. No worker or held unit participates.
        var reader = new LegacyReviewRefusal();
        reader.encryption = encryption;
        reader.mapper = mapper;
        reader.deliveries = delivery;
        var restarted = new WorkPublicationRecheck();
        restarted.refusals = reader;
        QuarkusMock.installMockForType(restarted, WorkPublicationRecheck.class);
        var paid = store.load(id);
        int revision = store.history(id).size();
        int sent = publications.size();
        assertEquals("The forge refused the push.", runs.find(run).orElseThrow().failureDetail());
        assertFalse(mapper.writeValueAsString(fixResource.get(id)).contains("TEST-secret"));
        remote(HEAD);
        for (int status : List.of(200, 409)) {
            given().contentType("application/json").body(new WorkItemResource.Resume(revision, false))
                    .post("/api/work-items/" + id + "/resume").then().statusCode(status);
        }
        freshObserver().advance(id);
        observer.advance(id);
        var replacement = dispatchedFix();
        assertNotEquals(run, replacement.runId());
        assertEquals(HEAD, replacement.execution().baseCommit());
        var rounds = fixResource.get(id).rounds();
        assertEquals(2, rounds.size());
        assertTrue(rounds.getFirst().superseded());
        assertEquals(run, rounds.getFirst().runId());
        assertEquals(8, rounds.getFirst().targets().size());
        assertEquals("review_fix_stopped", rounds.getFirst().reason());
        assertEquals("fixing", rounds.getLast().state());
        var current = store.load(id);
        assertEquals(paid.generation(), current.generation());
        assertEquals(paid.progress().runs(), current.progress().runs());
        assertEquals(paid.progress().repairs() + 1, current.progress().repairs());
        assertEquals(paid.progress().costMillicents(), current.progress().costMillicents());
        assertEquals(sent, publications.size());
        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", run));
        assertFalse(mapper.writeValueAsString(store.history(id)).contains("TEST-secret"));
    }

    @Test void aCurrentConflictCanReplaceTheOldFindings() throws Exception {
        incident();
        remote(HEAD);
        waitingOnConflict(id);
        conflicts(HEAD);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        freshObserver().advance(id);
        assertEquals(TIP, dispatchedFix().mergedBaseTip());
        var rounds = fixResource.get(id).rounds();
        assertEquals(2, rounds.size());
        assertTrue(rounds.getFirst().superseded());
        assertEquals("conflict", rounds.getLast().targetKind());
    }

    @ParameterizedTest
    @ValueSource(strings = {"label", "unrelated", "pushed", "push-facts", "missing", "pending", "generic", "other-diagnostic", "wrong-ref", "terminal", "stop"})
    void insufficientOrConflictingEvidenceCannotFreeTheHead(String scenario) throws Exception {
        incident();
        remote(HEAD);
        switch (scenario) {
            case "label" -> {
                execute("UPDATE work_review_fix SET note=NULL WHERE work_item_id=?", id);
                execute("UPDATE factory_run SET failure_detail=NULL WHERE run_id=?", run);
                execute("UPDATE work_run_effect SET result_payload=NULL WHERE run_id=?", run);
            }
            case "unrelated" -> {
                execute("UPDATE factory_run SET failure_detail='TEST-other' WHERE run_id=?", run);
                execute("UPDATE factory_run SET failure_detail='PUSH_REJECTED: PushRefusedException: the forge refused the push: refs/heads/'"
                        + "||branch||': REJECTED_OTHER_REASON (Internal Error: commit_refs_rules)' WHERE run_id=?",
                        store.load(id).progress().execution().runId());
            }
            case "pushed" -> execute("UPDATE factory_run SET pushed_ref='refs/heads/'||branch WHERE run_id=?", run);
            case "push-facts" -> execute("UPDATE factory_run SET failure_facts='{\"pushed\":true}' WHERE run_id=?", run);
            case "missing" -> execute("UPDATE factory_run SET failure_detail=NULL WHERE run_id=?", run);
            case "pending" -> execute("UPDATE work_delivery_effect SET state='publishing' WHERE run_id=?", run);
            case "generic" -> execute("UPDATE factory_run SET failure_detail='PUSH_REJECTED: TEST generic' WHERE run_id=?", run);
            case "wrong-ref" -> execute("UPDATE factory_run SET failure_detail=replace(failure_detail,branch,'TEST-other') WHERE run_id=?", run);
            case "other-diagnostic" -> {
                var failed = new RunResult.RunFailed(run, "PUBLISHER_FAILED",
                        "PUSH_REJECTED: PushRefusedException: the forge refused the push: refs/heads/" + branch
                                + ": REJECTED_OTHER_REASON (rule violation)", false, null, List.of());
                try (var c = dataSource.getConnection();
                     var ps = c.prepareStatement("UPDATE work_run_effect SET result_payload=? WHERE run_id=?")) {
                    ps.setBytes(1, encryption.encrypt(mapper.writeValueAsBytes(failed), "work-run-result:" + run));
                    ps.setString(2, run);
                    assertEquals(1, ps.executeUpdate());
                }
            }
            case "terminal" -> {
                var pushed = new RunResult.RunFinished(run, "refs/heads/" + branch, List.of("TEST-file"), List.of(),
                        Map.of("INPUT", 7L), false, List.of());
                try (var c = dataSource.getConnection();
                     var ps = c.prepareStatement("UPDATE work_run_effect SET result_payload=? WHERE run_id=?")) {
                    ps.setBytes(1, encryption.encrypt(mapper.writeValueAsBytes(pushed), "work-run-result:" + run));
                    ps.setString(2, run);
                    assertEquals(1, ps.executeUpdate());
                }
            }
            case "stop" -> assertEquals(200, stop(id).status());
        }
        var outcome = transitions.resume(id, store.history(id).size(), false);
        assertEquals(List.of("pending", "stop").contains(scenario) ? 409 : 200, outcome.status());
        freshObserver().advance(id);
        var rounds = fixResource.get(id).rounds();
        assertEquals(1, rounds.size());
        assertFalse(rounds.getFirst().superseded());
    }

    @Test void inconclusiveOrChangedBranchKeepsTheOriginalHandOff() throws Exception {
        incident();
        int revision = store.history(id).size();
        assertEquals(409, transitions.resume(id, revision, false).status());
        for (String head : List.of(MOVED, FIXED)) {
            remote(head);
            assertEquals(409, transitions.resume(id, revision, false).status());
        }
        assertEquals(revision, store.history(id).size());
        assertFalse(fixResource.get(id).rounds().getFirst().superseded());
    }

    /** Restore the incident into an isolated 0.3.6 schema, then load the migrated evidence
     * into the application fixture with the same event stream, accounts and encryption keys. */
    private void upgrade() throws SQLException {
        String schema = "test_incident_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("156").load().migrate();
        try (var c = dataSource.getConnection(); var st = c.createStatement()) {
            String original = c.getSchema();
            try {
                c.setSchema(schema);
                copy(c, new Fixture(original, "repository", "id", "review_llm_provider_id"), repository);
                copy(c, new Fixture(original, "scm_provider", "id", null), account);
                copy(c, new Fixture(original, "work_source", "id", null), source);
                copy(c, new Fixture(original, "work_item", "id", "profile_id"), id);
                copy(c, new Fixture(original, "work_phase_attempt", "work_item_id", null), id);
                copy(c, new Fixture(original, "factory_run", "run_id", "harness_credential_id"), run);
                copy(c, new Fixture(original, "work_run_effect", "run_id", null), run);
                copy(c, new Fixture(original, "work_delivery_effect", "run_id", null), run);
                copy(c, new Fixture(original, "work_review_fix", "work_item_id", null), id);
                Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).load().migrate();
                c.setSchema(original);
                assertEquals(1, st.executeUpdate("UPDATE work_review_fix f SET superseded=u.superseded,reason=u.reason,"
                        + "note=u.note,targets=u.targets FROM " + schema + ".work_review_fix u WHERE f.fix_id=u.fix_id"));
                assertEquals(1, st.executeUpdate("UPDATE factory_run r SET failure_cause=u.failure_cause,failure_detail=u.failure_detail"
                        + " FROM " + schema + ".factory_run u WHERE r.run_id=u.run_id"));
                assertEquals(1, st.executeUpdate("UPDATE work_run_effect e SET result_payload=u.result_payload"
                        + " FROM " + schema + ".work_run_effect u WHERE e.attempt_id=u.attempt_id"));
                assertEquals(1, st.executeUpdate("UPDATE work_delivery_effect d SET state=u.state,reason=u.reason,permit=u.permit,"
                        + "parked_fix_id=u.parked_fix_id,parked_available=u.parked_available FROM " + schema
                        + ".work_delivery_effect u WHERE d.attempt_id=u.attempt_id"));
            } finally {
                c.setSchema(original);
                st.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private record Fixture(String original, String table, String key, String omit) {}

    private void copy(Connection c, Fixture fixture, Object value) throws SQLException {
        String original = fixture.original(), table = fixture.table(), key = fixture.key(), omit = fixture.omit();
        String row = omit == null ? "to_jsonb(t)" : "to_jsonb(t) - '" + omit + "'";
        try (var ps = c.prepareStatement("INSERT INTO " + table + " SELECT (jsonb_populate_record(NULL::" + table
                + ", " + row + ")).* FROM " + original + "." + table + " t WHERE t." + key + "=?")) {
            ps.setObject(1, value);
            assertTrue(ps.executeUpdate() > 0, table);
        }
    }
}
