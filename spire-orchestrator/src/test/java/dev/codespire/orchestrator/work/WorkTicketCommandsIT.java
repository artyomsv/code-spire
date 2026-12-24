package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** What a comment and a command on the ticket do (artyomsv/code-spire#621, artyomsv/code-spire#614). */
@QuarkusTest
class WorkTicketCommandsIT extends WorkGateFixture {
    private static final String ALLOWED = "900123";
    @Inject WorkSourceEffects effects;

    private void says(long id, String text, Instant at) throws Exception {
        intake.accept(comment(new TicketComment(id, text, ALLOWED, at), "TEST-delivery-" + id));
    }

    private long receipts(String outcome) throws Exception {
        return count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND channel='tracker' AND outcome=?", itemId, outcome);
    }

    private void stillOpen(WorkGate gate) {
        WorkItemEvent item = store.load(itemId);
        assertEquals(gate, item.gate());
        assertEquals("waiting_approval", item.workflowStatus());
    }

    /** Sends the reply to one comment and reads what the tracker got. */
    private String posted(long id) throws Exception {
        forge.stubFor(get(urlEqualTo(path + "/comments?per_page=100&page=1")).willReturn(okJson("[]")));
        forge.stubFor(post(urlEqualTo(path + "/comments")).willReturn(okJson("{\"id\":70999}")));
        assertTrue(effects.dispatch(WorkSourceEffects.replyId(itemId, "tracker", String.valueOf(id))));
        var requests = forge.findAll(postRequestedFor(urlEqualTo(path + "/comments")));
        assertEquals(1, requests.size());
        return mapper.readTree(requests.getFirst().getBodyAsString()).path("body").asText();
    }

    @Test
    void aBareApproveAnswersTheOnlyOpenDecision() throws Exception {
        WorkGate gate = planGate();

        says(70101, " /approve \n", gate.openedAt().plusSeconds(1));

        WorkGate answered = transitions.gateFromHistory(itemId, gate.id());
        assertEquals("APPROVED", answered.state());
        assertEquals("tracker", answered.channel());
        assertEquals(ALLOWED, answered.resolver());
        assertNotEquals("suspended", store.load(itemId).workflowStatus());
        assertEquals(0, replies());
    }

    @Test
    void aBareRejectStopsTheItem() throws Exception {
        WorkGate gate = planGate();

        says(70102, "/reject", gate.openedAt().plusSeconds(1));

        assertEquals("REJECTED", transitions.gateFromHistory(itemId, gate.id()).state());
        assertEquals("stopped", store.load(itemId).workflowStatus());
        assertEquals("gate_rejected", store.load(itemId).reason());
    }

    /** The receipt is written after the answer commits, so a crash between them delivers an answered command again. */
    @Test
    void aBareAnswerDeliveredAgainWithoutItsReceiptIsNotRefused() throws Exception {
        WorkGate gate = planGate();
        Instant later = gate.openedAt().plusSeconds(1);
        says(70103, "/approve", later);
        long revision = store.history(itemId).size();
        execute("DELETE FROM work_activity_receipt WHERE work_item_id=?", itemId);

        says(70103, "/approve", later);

        assertEquals(revision, store.history(itemId).size());
        assertEquals(1, receipts("gate_answer:answer_already_applied"));
        assertEquals(0, replies());
    }

    @Test
    void aBareCommandNotNewerThanTheDecisionIsRefusedWithTheRightCommand() throws Exception {
        WorkGate gate = planGate();

        says(70104, "/approve", gate.openedAt());
        says(70104, "/approve", gate.openedAt());

        stillOpen(gate);
        assertEquals(1, receipts("command_refused:command_before_decision"));
        assertEquals(1, replies(), "one delivery gets one reply");
        String body = posted(70104);
        assertTrue(body.contains("```\n" + command(gate) + "\n```"), body);
        assertTrue(body.contains("not newer than the open decision"), body);
    }

    @Test
    void aBareCommandWithNoTimeIsRefused() throws Exception {
        WorkGate gate = planGate();

        says(70105, "/approve", null);

        stillOpen(gate);
        assertEquals(1, receipts("command_refused:command_time_unknown"));
    }

    @Test
    void aBareCommandNeverChoosesBetweenTwoOpenDecisions() throws Exception {
        WorkGate gate = planGate();
        execute("""
                INSERT INTO work_item_gate(id,work_item_id,generation,phase,state,version,item_revision,policy_revision,artifact,opened_at,expires_at)
                SELECT gen_random_uuid(),work_item_id,generation,'land',state,version,item_revision,policy_revision,artifact,opened_at,expires_at
                FROM work_item_gate WHERE work_item_id=?""", itemId);

        says(70106, "/approve", gate.openedAt().plusSeconds(1));

        stillOpen(gate);
        assertEquals(1, receipts("command_refused:several_open_decisions"));
    }

    @ParameterizedTest
    @CsvSource({"/approve looks good to me,command_incomplete", "/Approve,command_incomplete",
            "/reject 10000000-0000-0000-0000-000000000001 1 -,gate_unknown", "/fix,command_not_for_ticket"})
    void aCommandThatCannotAnswerIsRefusedAndNeverSuspends(String text, String reason) throws Exception {
        WorkGate gate = planGate();

        says(70107, text, gate.openedAt().plusSeconds(1));

        stillOpen(gate);
        assertEquals(1, receipts("command_refused:" + reason));
        assertEquals(1, replies());
    }

    @Test
    void aCompleteCommandWithAnotherDigestIsRefusedWithTheRightOne() throws Exception {
        WorkGate gate = planGate();

        says(70108, command(gate).replaceFirst(" -$", " " + "d".repeat(64)), gate.openedAt().plusSeconds(1));

        stillOpen(gate);
        assertEquals(1, receipts("command_refused:gate_binding_mismatch"));
        assertTrue(posted(70108).contains(command(gate)));
    }

    @Test
    void aCommandAfterTheAnswerIsToldThatNoDecisionIsOpen() throws Exception {
        WorkGate gate = planGate();
        says(70109, "/reject", gate.openedAt().plusSeconds(1));
        long revision = store.history(itemId).size();

        says(70110, "/approve", gate.openedAt().plusSeconds(2));

        assertEquals(revision, store.history(itemId).size());
        assertEquals(1, receipts("command_refused:no_open_decision"));
        assertFalse(posted(70110).contains(gate.id().toString()), "a closed decision has no command");
    }

    @Test
    void aPersonNotOnTheListGetsNoAuthorityAndNoReply() throws Exception {
        WorkGate gate = planGate();

        intake.accept(comment(new TicketComment(70111, "/approve", "900456", gate.openedAt().plusSeconds(1)), "TEST-outsider"));

        stillOpen(gate);
        assertEquals(1, receipts("command_not_allowed"));
        assertEquals(0, replies());
    }

    /** The factory's account is on the list here, so only the machine rule keeps the reply away. */
    @Test
    void theFactorysOwnCommentGetsNoReply() throws Exception {
        WorkGate gate = planGate();
        execute("UPDATE scm_provider SET bot_account_id='900123' WHERE id=?", account);

        says(70112, "/approve", gate.openedAt().plusSeconds(1));
        says(70113, command(gate).replace(" 1 ", " 2 "), gate.openedAt().plusSeconds(1));

        stillOpen(gate);
        assertEquals(1, receipts("recorded_machine"));
        assertEquals(1, receipts("command_refused:gate_binding_mismatch"));
        assertEquals(0, replies());
    }

    @Test
    void aPlainCommentOnAnItemAtWorkChangesNothing() throws Exception {
        WorkGate gate = planGate();
        long revision = store.history(itemId).size();

        says(70114, "TEST I would approve this, but why step 2?", gate.openedAt().plusSeconds(1));

        stillOpen(gate);
        assertEquals(revision, store.history(itemId).size());
        assertEquals(1, receipts("recorded_comment"));
        assertEquals(0, replies());
    }

    @ParameterizedTest
    @CsvSource({"TEST a question,recorded_comment", "/approve,not_admitted", "/fix,not_admitted"})
    void aCommentOnATicketTheFactoryNeverStartedChangesNothing(String text, String outcome) throws Exception {
        configureClamp();
        assertEquals(itemId, store.reconcile(sources.get(source).orElseThrow(), policies.get(repository).revision(),
                new WorkEvidence(issue, List.of(), null), "TEST-discovery"));
        WorkItemEvent before = store.load(itemId);
        assertEquals("not_eligible", before.workflowStatus());

        says(70115, text, Instant.now());

        assertEquals(before, store.load(itemId));
        assertEquals(1, store.history(itemId).size());
        assertEquals(1, receipts(outcome));
        assertEquals(0, replies());
    }
}
