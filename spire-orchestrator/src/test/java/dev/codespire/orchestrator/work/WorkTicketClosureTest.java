package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import dev.codespire.worksource.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@io.quarkus.test.security.TestSecurity(user="TEST-operator",roles="spire-admin")
class WorkTicketClosureTest extends WorkTicketClosureFixture {
    @Inject WorkTicketClosure closure;
    @Inject WorkLimitRaises raises;
    @Inject WorkItemControl control;

    private WorkTicketClosure.Binding before() {
        return closure.beforeRead(sources.get(source).orElseThrow(), policies.get(repository).revision(), issue.ref());
    }

    private WorkSource.Fetch.Found ticketRead(WorkIssueLocation location, WorkTicket.State state) {
        return new WorkSource.Fetch.Found(new WorkTicket(location, "TEST-title", "TEST-body", "closed",
                Set.of(LABEL), null, Instant.now(), state));
    }

    private boolean close(WorkTicketClosure.Binding binding) {
        return closure.reconcile(binding, ticketRead(issue, WorkTicket.State.CLOSED));
    }

    @ParameterizedTest
    @CsvSource({"awaiting_input,plan_invalid", "waiting_approval,approval_required", "suspended,human_takeover",
            "stopped,gate_expired", "failed,phase_failed", "capability_unavailable,plan_unavailable"})
    void oneDecisionKeepsThePlanAndItsPast(String status, String reason) throws Exception {
        var prior = plan(status, reason);
        var binding = before();
        var original = store.history(itemId);
        assertTrue(close(binding));
        assertFalse(close(binding));
        assertFalse(close(before()));
        var done = store.load(itemId);
        assertEquals(WorkItemLifecycle.state(prior, "completed", "ticket_closed_externally",
                "TICKET_CLOSED_EXTERNALLY", null, prior.progress().reserve(false)), done);
        assertEquals(original.size() + 1, store.history(itemId).size());
        assertEquals(original, store.history(itemId).subList(0, original.size()));
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND revision=? AND workflow_status='completed'"
                + " AND NOT slot_reserved AND NOT policy_clamped", itemId, original.size() + 1));
        assertEquals(1, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND state='completed'", itemId));
        assertEquals(0, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='OPEN'", itemId));
        var gate = selections.gateFromHistory(itemId, prior.gate().id());
        if ("waiting_approval".equals(status)) assertEquals("SUPERSEDED", gate.state());
        else assertEquals(prior.gate(), gate);
        for (String table : Set.of("work_run_effect", "work_verify_effect", "work_delivery_effect", "work_land_effect",
                "work_prepare_effect", "work_tracker_outbox", "factory_run"))
            assertEquals(0, count("SELECT count(*) FROM " + table + " WHERE work_item_id=?", itemId), table);
    }

    @Test void signedCloseNeedsNoDiscoveryOrLabelAuditAndRedeliveryIsHarmless() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        var history = store.history(itemId);
        var closed = ticket().put("state", "closed").put("title", "TEST-closed-title")
                .put("updated_at", "2026-09-14T12:00:00Z");
        closed.putArray("labels");
        var delivery = signed("900123", closed, "closed");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        forge.resetRequests();
        assertEquals(itemId, intake.accept(delivery));
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        assertEquals("SUPERSEDED", selections.gateFromHistory(itemId, prior.gate().id()).state());
        intake.accept(delivery);
        assertEquals(history.size() + 1, store.history(itemId).size());
        assertEquals(prior.policy(), store.load(itemId).policy());
        try (var c = dataSource.getConnection()) {
            assertEquals("TEST-closed-title", titles.read(c, java.util.List.of(itemId)).get(itemId));
        }
        assertEquals(0, count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=?", itemId));
        assertEquals(2, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertTrue(forge.findAll(getRequestedFor(urlPathEqualTo(path + "/timeline"))).isEmpty());
        assertTrue(forge.findAll(getRequestedFor(urlPathEqualTo("/repos/" + scope + "/issues"))).isEmpty());

        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString())));
        intake.accept(signed("900123", "reopened"));
        assertEquals(history.size() + 1, store.history(itemId).size());
    }

    @Test void aNewDecisionDuringTheTicketReadInvalidatesTheNotification() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        var closed = ticket().put("state", "closed");
        var delivery = signed("900123", closed, "closed");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        var concurrent = new WorkItemIntake();
        concurrent.policies = policies;
        concurrent.store = store;
        concurrent.closure = closure;
        concurrent.sources = new WorkSourceRegistry() {
            @Override public java.util.Optional<Source> get(UUID id) { return sources.get(id); }
            @Override public WorkSource client(Source source) {
                // Opening a client already does remote I/O. The revision must be bound before this.
                append(WorkItemLifecycle.state(prior, "stopped", "gate_expired", "WORK_ITEM_REFUSED",
                        prior.gate().resolve("EXPIRED", null, null, null), prior.progress()));
                return sources.client(source);
            }
        };
        assertEquals(itemId, concurrent.accept(delivery));
        assertEquals("gate_expired", store.load(itemId).reason());
    }

    private boolean approvalAttention(String code) {
        List<Map<String, Object>> rows = given().get("/api/attention").then().statusCode(200)
                .extract().jsonPath().getList("$");
        return rows.stream().anyMatch(row -> code.equals(row.get("code")) && issue.issueKey().equals(row.get("subject")));
    }

    @ParameterizedTest
    @CsvSource({"awaiting_input,plan_invalid", "suspended,human_takeover", "stopped,gate_expired",
            "waiting_approval,approval_required"})
    void fullScanMovesThePlanToFinishedAndWithdrawsAttention(String status, String reason) throws Exception {
        plan(status, reason);
        long revision = store.history(itemId).size();
        assertEquals("gate_expired".equals(reason), approvalAttention("WORK_APPROVAL_EXPIRED"));
        assertEquals("waiting_approval".equals(status), approvalAttention("WORK_APPROVAL_OPEN"));
        lists();
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("state", "closed").toString())));
        assertTrue(scanner.scan(source));

        WorkClosureAssertions.finished(repository, itemId, "plan");
        assertFalse(approvalAttention("WORK_APPROVAL_EXPIRED"));
        assertFalse(approvalAttention("WORK_APPROVAL_OPEN"));
        assertTrue(given().queryParam("item", itemId).get("/api/approvals").then().statusCode(200)
                .extract().jsonPath().getList("$").isEmpty());
        var past = given().queryParam("item", itemId).queryParam("history", true).get("/api/approvals")
                .then().statusCode(200).extract().jsonPath();
        assertEquals(List.of("waiting_approval".equals(status) ? "SUPERSEDED" : "EXPIRED"), past.getList("gate.state"));
        assertEquals(409, selections.resume(itemId, revision, false).status());
        assertEquals(409, raises.raise(new WorkLimitRaises.Command(itemId, revision, false, 1, 0,
                "TEST-late", null, "TEST-operator")).status());
        assertEquals(revision + 1, store.history(itemId).size());
    }

    @Test void aListedCandidateUsesTheSameGuardedCloseWithoutAnAudit() throws Exception {
        plan("suspended", "human_takeover");
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/issues"))
                .willReturn(okJson(mapper.createArrayNode().add(ticket()).toString())));
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("state", "closed").toString())));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        assertEquals(1, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertTrue(forge.findAll(getRequestedFor(urlPathEqualTo(path + "/timeline"))).isEmpty());
    }

    @Test void delayedCloseAfterReopeningUsesTheOpenTicket() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        forge.resetRequests();
        intake.accept(signed("900123", ticket().put("state", "closed"), "closed"));
        assertEquals(prior, store.load(itemId));
        assertEquals(2, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertEquals(1, forge.findAll(getRequestedFor(urlPathEqualTo(path + "/timeline"))).size());
    }

    @Test void failedReadsLeaveTheGateOpenForASuccessfulRedelivery() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        var closed = ticket().put("state", "closed");
        var delivery = signed("900123", closed, "closed");
        for (var response : java.util.List.of(aResponse().withStatus(403), aResponse().withStatus(504),
                aResponse().withStatus(429).withHeader("Retry-After", "120"), okJson("{"),
                okJson(ticket().put("state", "unknown").toString()),
                okJson(ticket().put("id", 50002).put("state", "closed").toString()))) {
            forge.stubFor(get(urlEqualTo(path)).willReturn(response));
            assertNull(intake.accept(delivery));
            assertEquals(prior, store.load(itemId));
            assertEquals("OPEN", selections.gateFromHistory(itemId, prior.gate().id()).state());
        }
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        intake.accept(delivery);
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        assertEquals("healthy", sources.get(source).orElseThrow().health());
    }

    @Test void closedLabelledTicketCannotCreateWorkOrChangePreparation() throws Exception {
        var closed = ticket().put("state", "closed");
        var stub = forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        assertNull(intake.accept(signed("900123")));
        assertTrue(store.history(itemId).isEmpty());
        forge.removeStub(stub);
        intake.accept(signed("900123"));
        var preparing = store.history(itemId);
        assertFalse(preparing.isEmpty());
        closed.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        intake.accept(signed("900123", closed, "closed"));
        assertEquals(preparing, store.history(itemId));
    }

    @Test void reopeningWithoutAPendingRetryInvalidatesAnOlderClose() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        var stale = before();
        assertNull(stale.recheck());
        closure.reopened(before());
        assertFalse(close(stale));
        assertEquals(prior, store.load(itemId));
        assertEquals("OPEN", selections.gateFromHistory(itemId, prior.gate().id()).state());
    }

    @Test void lateOpenCannotDiscardANewerRequestAndRetirementClearsIt() throws Exception {
        intake.accept(signed("900123"));
        assertFalse(close(before()));
        var stale = before();
        assertNotNull(stale.recheck());
        assertFalse(close(stale));
        closure.reopened(stale);
        assertNotNull(before().recheck());
        intake.accept(signed("900123", "reopened"));
        assertNull(before().recheck());

        assertFalse(close(before()));
        assertNotNull(before().recheck());
        var item = store.load(itemId);
        append(WorkItemLifecycle.state(item, "retired", "issue_deleted", "WORK_ITEM_RETIRED",
                null, item.progress()));
        assertFalse(close(stale));
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", itemId));
    }

    @Test void failedSetupIsNoLongerPreparing() throws Exception {
        intake.accept(signed("900123"));
        var preparing = before();
        assertTrue(preparing.preparing());
        executeWith("INSERT INTO work_item_preparation_attempt(work_item_id,generation,reason,retry_after)"
                + " VALUES (?,?,'tracker_unavailable',now())", itemId, preparing.generation());
        assertFalse(before().preparing());
        assertTrue(close(before()));
    }

    @Test void queuedAndUncertainBuildsKeepTheGateUntilWithdrawn() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        UUID attempt = UUID.randomUUID();
        executeWith("INSERT INTO work_phase_attempt(id,work_item_id,generation,phase,state,started_at)"
                + " VALUES (?,?,?,'build','started',now())", attempt, itemId, prior.generation());
        assertFalse(close(before()), "unexplained started attempt");
        executeWith("INSERT INTO work_run_effect(attempt_id,work_item_id,generation,state) VALUES (?,?,?,'pending')",
                attempt, itemId, prior.generation());
        assertFalse(close(before()));
        execute("UPDATE work_run_effect SET state='uncertain' WHERE attempt_id=?", attempt);
        assertFalse(close(before()));
        assertEquals(prior, store.load(itemId));
        execute("UPDATE work_run_effect SET state='refused' WHERE attempt_id=?", attempt);
        assertTrue(close(before()));
    }

    @Test void supersededGateCannotAdvanceOrExpireAndStaleActionsAreRefused() throws Exception {
        var gate = plan("waiting_approval", "approval_required").gate();
        var binding = before();
        assertTrue(close(binding));
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='SUPERSEDED' AND version=2", gate.id()));
        for (boolean approval : new boolean[]{true, false})
            assertEquals(409, selections.answer(gate.id(), gate.version(), "TEST-late", approval, null, "TEST-operator").status());
        selections.expire(gate.id());
        for (long revision : new long[]{binding.revision(), binding.revision() + 1}) {
            assertEquals(409, selections.resume(itemId, revision, false).status());
            var resume = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, revision, "TEST-binding", "TEST-note");
            assertEquals(409, control.resume(itemId, "TEST-operator", resume).status());
            assertEquals(409, raises.raise(new WorkLimitRaises.Command(itemId, revision, false, 1, 0,
                    "TEST-late", null, "TEST-operator")).status());
        }
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("state", "closed").toString())));
        assertEquals("readmission_requires_open_ticket", selections.resume(itemId, binding.revision() + 1, true).reason());
        assertEquals(binding.revision() + 1, store.history(itemId).size());
    }

    private void readmit(int revision, boolean regenerate, int status) {
        given().contentType("application/json")
                .body(Map.of("expectedRevision", revision, "readmit", true, "regenerate", regenerate))
                .post("/api/work-items/{id}/resume", itemId).then().statusCode(status);
    }

    @Test
    @io.quarkus.test.security.TestSecurity(user="TEST-viewer", roles="spire-viewer")
    void viewerCannotReadmitEitherWay() throws Exception {
        plan("awaiting_input", "plan_invalid");
        assertTrue(close(before()));
        var history = store.history(itemId);
        forge.resetRequests();
        readmit(history.size(), false, 403);
        readmit(history.size(), true, 403);
        assertTrue(forge.getAllServeEvents().isEmpty());
        assertEquals(history, store.history(itemId));
    }

    @ParameterizedTest
    @ValueSource(booleans={false, true})
    void onlyFreshOpenAdmissionStartsOneGenerationUnderCurrentPolicy(boolean regenerate) throws Exception {
        var prior = plan("stopped", "gate_expired");
        assertTrue(close(before()));
        var history = store.history(itemId);
        int revision = history.size();
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("state", "closed").toString())));
        readmit(revision, regenerate, 409);
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("state", "TEST-unknown").toString())));
        readmit(revision, regenerate, 409);
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("id", 50002).toString())));
        readmit(revision, regenerate, 503);
        forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(503)));
        readmit(revision, regenerate, 503);
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString())));
        forge.stubFor(get(urlEqualTo(path + "/timeline?per_page=100&page=1")).willReturn(aResponse().withStatus(503)));
        readmit(revision, regenerate, 503);
        audit("900123");
        readmit(revision - 1, regenerate, 409);
        readmit(revision, regenerate, 409); // The old profile has no spend authority.
        var old = policies.get(repository).ceiling();
        policies.createVersion(new WorkPolicy.Profile(profile, old.name(), 2, old.precedence(), old.modes(),
                new WorkPolicyLimits(3600, 5, 10, 7200, 100000, 100, Set.of())));
        var pin = new WorkPolicyRegistry.Pin(profile, 2);
        policies.save(repository, new WorkPolicyRegistry.Input(1, pin, Map.of()));
        readmit(revision, regenerate, 409);
        policies.save(repository, new WorkPolicyRegistry.Input(2, pin, Map.of(LABEL, pin)));
        intake.reconcile(sources.get(source).orElseThrow(), issue, null, "TEST-reopened");
        assertEquals(409, selections.resume(itemId, revision, false).status());
        var observed = selections.observe(store.load(itemId));
        assertEquals(409, selections.advance(itemId, revision, observed, true, null).status());
        assertEquals(history, store.history(itemId));

        readmit(revision, regenerate, 200);
        var next = store.load(itemId);
        assertEquals(prior.generation() + 1, next.generation());
        assertEquals(2, next.admittedProfile().version());
        assertEquals(3, next.policyRevision());
        assertEquals("specification_to_write", next.reason());
        assertEquals(history, store.history(itemId).subList(0, revision));
        readmit(revision, regenerate, 409);
        assertEquals(1, WorkItemTransitions.facts(store.history(itemId)).stream()
                .filter(item -> "READMITTED".equals(item.milestone())).count());
    }

    @Test void rollbackRestoresTheOpenDecisionAndReservation() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        var binding = before();
        QuarkusTransaction.begin();
        try {
            assertTrue(close(binding));
        } finally {
            QuarkusTransaction.rollback();
        }
        assertEquals(prior, store.load(itemId));
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='OPEN'", prior.gate().id()));
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND slot_reserved AND revision=?", itemId, binding.revision()));
        assertTrue(close(binding));
    }

    @Test void twoReadersHaveOneWinner() throws Exception {
        plan("waiting_approval", "approval_required");
        var binding = before();
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> delivery = () -> { barrier.await(); return close(binding); };
            var first = pool.submit(delivery);
            var second = pool.submit(delivery);
            assertNotEquals(first.get(), second.get());
        }
        assertEquals(binding.revision() + 1, store.history(itemId).size());
    }

    @Test void unknownEvenWithMappedLabelAndUnconfirmedReadsLeaveNoDecision() throws Exception {
        assertFalse(close(before()));
        assertTrue(store.history(itemId).isEmpty());
        var prior = plan("waiting_approval", "approval_required");
        var binding = before();
        var ref = issue.ref();
        var other = new WorkIssueLocation(new WorkIssueRef(ref.type(), ref.origin(), ref.projectId(), "50002"),
                issue.issueKey(), issue.link());
        assertFalse(closure.reconcile(binding, ticketRead(other, WorkTicket.State.CLOSED)));
        assertFalse(closure.reconcile(binding, ticketRead(issue, WorkTicket.State.OPEN)));
        assertFalse(closure.reconcile(binding, ticketRead(issue, WorkTicket.State.UNKNOWN)));
        assertFalse(closure.reconcile(binding, new WorkSource.Fetch.Unavailable("TEST-timeout")));
        assertFalse(closure.reconcile(binding, new WorkSource.Fetch.Deleted()));
        assertEquals(prior, store.load(itemId));
        assertTrue(close(binding));
    }

    @Test void policyAndLabelObservationsCannotRebuildAnUnstartedCompletion() throws Exception {
        intake.accept(signed("900123"));
        assertFalse(close(before()), "the preparation sweep still owns this item");
        var prior = store.load(itemId);
        append(WorkItemLifecycle.state(prior, "stopped", "spec_off", "POLICY_OBSERVED", null, prior.progress()));
        assertTrue(close(before()));
        var completed = store.load(itemId);
        assertNull(completed.progress().attemptId());
        var pin = new WorkPolicyRegistry.Pin(profile, 1);
        policies.save(repository, new WorkPolicyRegistry.Input(1, pin, Map.of("TEST-other", pin)));
        intake.reconcile(sources.get(source).orElseThrow(), issue, null, "TEST-relabel");
        assertEquals(completed, store.load(itemId));
    }

    @ParameterizedTest
    @ValueSource(strings={"active", "not_eligible", "retired", "completed", "ignored"})
    void excludedStatusLeavesHistoryUntouched(String status) throws Exception {
        intake.accept(signed("900123"));
        var item = store.load(itemId);
        append(WorkItemLifecycle.state(item, status, "TEST-excluded", "POLICY_OBSERVED", null, item.progress()));
        var history = store.history(itemId);
        assertFalse(close(before()));
        assertEquals(history, store.history(itemId));
    }

    @Test void changesToTheItemPolicyAndSourceInvalidateEarlierReads() throws Exception {
        var prior = plan("awaiting_input", "plan_invalid");
        var old = before();
        append(prior.withMilestone("POLICY_OBSERVED"));
        assertFalse(close(old));
        var policy = before();
        var pin = new WorkPolicyRegistry.Pin(profile, 1);
        policies.save(repository, new WorkPolicyRegistry.Input(1, pin, Map.of(LABEL, pin)));
        assertFalse(close(policy));
        var authority = before();
        allowAnotherActor();
        assertFalse(close(authority));
        var visible = before();
        execute("UPDATE work_item SET left_out=true WHERE id=?", itemId);
        assertFalse(close(visible));
        assertFalse(close(before()));
        assertEquals(old.revision() + 1, store.history(itemId).size());
    }

    @ParameterizedTest
    @ValueSource(strings={"WORK_ITEM_RETIRED", "WORK_ITEM_LANDED", "TICKET_CLOSED_EXTERNALLY"})
    void aLaterStopCannotHideATerminalFact(String milestone) throws Exception {
        var prior = plan("stopped", "gate_expired");
        append(WorkItemLifecycle.state(prior, "WORK_ITEM_RETIRED".equals(milestone) ? "retired" : "completed",
                "TEST-terminal", milestone, null, prior.progress().reserve(false)));
        append(prior);
        assertFalse(close(before()));
        assertEquals(prior, store.load(itemId));
    }
}
