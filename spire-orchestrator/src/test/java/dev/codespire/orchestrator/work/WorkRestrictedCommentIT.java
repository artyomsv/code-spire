package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.ActivityCommand;
import dev.codespire.contract.event.IntegrationEvent.RepositoryActivity;
import dev.codespire.contract.work.WorkGate;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The ticket never tells its readers about a comment that only some of them can read (artyomsv/code-spire#621). */
@QuarkusTest
class WorkRestrictedCommentIT extends WorkTicketCommandFixture {

    @Test
    void aRefusedCommandInARestrictedCommentIsRecordedWithNoReply() throws Exception {
        WorkGate gate = planGate();

        saysToSome(70401, "/reject", gate.openedAt());

        stillOpen(gate);
        assertEquals(1, receipts("command_refused:command_before_decision"));
        assertEquals(0, replies());

        says(70402, "/reject", gate.openedAt());
        assertEquals(1, replies(), "the same command in a comment that everyone reads is answered");
    }

    @Test
    void anAnswerInARestrictedCommentStillCounts() throws Exception {
        WorkGate gate = planGate();

        saysToSome(70403, "/approve", wellAfter(gate));

        assertEquals("APPROVED", transitions.gateFromHistory(itemId, gate.id()).state());
        assertEquals(ALLOWED, transitions.gateFromHistory(itemId, gate.id()).resolver());
        assertEquals(0, replies());
    }

    /** An older gateway does not say who can read the comment. */
    @Test
    void aCommentWhoseReadersAreNotKnownGetsNoReply() throws Exception {
        WorkGate gate = planGate();
        ObjectNode delivery = delivery(70404, "/fix", gate.openedAt());
        assertNotNull(activity(delivery).remove("unrestricted"), "a gateway of this version says it");

        intake.on(mapper.writeValueAsString(delivery));

        assertEquals(1, receipts("command_refused:command_not_for_ticket"));
        assertEquals(0, replies());
    }

    @Test
    void aRestrictedCommandOnThePullRequestIsRecordedWithNoReplyOnTheTicket() throws Exception {
        landGate();

        channels.activity(repository, event("comment", ALLOWED).withCommand(ActivityCommand.readBySome("approve")), "TEST-internal");

        assertEquals("waiting_approval", store.load(itemId).workflowStatus());
        assertEquals(1, refusedOnThePullRequest());
        assertEquals(0, replies());

        channels.activity(repository, event("comment", ALLOWED).withCommand(ActivityCommand.readByEveryone("approve")), "TEST-ordinary");
        assertEquals(2, refusedOnThePullRequest());
        assertEquals(1, replies());
    }

    /** Nobody could ask the tracker about such a comment before the reply is posted. */
    @Test
    void aCommandOnThePullRequestWithoutACommentIdIsRecordedWithNoReply() throws Exception {
        landGate();
        RepositoryActivity known = event("comment", ALLOWED);
        RepositoryActivity unnamed = new RepositoryActivity(known.repo(), known.kind(), known.actorId(), known.branch(), known.head(),
                known.prId(), known.reviewId(), null, false);

        channels.activity(repository, unnamed.withCommand(ActivityCommand.readByEveryone("approve")), "TEST-unnamed");

        assertEquals(1, refusedOnThePullRequest());
        assertEquals(0, replies());
    }

    /** A private repository can have its tickets in a project that more people read. */
    @Test
    void aPullRequestCommandIsNotAnsweredOnATicketInAnotherTracker() throws Exception {
        landGate();
        ticketsLiveIn("UPDATE work_source SET type='JIRA',origin='https://test-jira.invalid',external_project_id='20002',external_scope='TEST' WHERE id=?");
        refusedWithNoReply();
    }

    @Test
    void aPullRequestCommandIsNotAnsweredOnATicketOfAnotherRepository() throws Exception {
        landGate();
        ticketsLiveIn("UPDATE work_source SET external_scope='TEST-other/repository' WHERE id=?");
        refusedWithNoReply();
    }

    @Test
    void aPullRequestCommandIsNotAnsweredOnATicketOfAnotherHost() throws Exception {
        landGate();
        ticketsLiveIn("UPDATE work_source SET origin='https://test-forge.invalid' WHERE id=?");
        refusedWithNoReply();
    }

    private void ticketsLiveIn(String sql) throws Exception {
        execute(sql, source);
        assertTrue(sources.get(source).orElseThrow().enabled(), "only the readers may keep the reply back");
    }

    /** The command does what it does anywhere: it is settled with its receipt and is no takeover. */
    private void refusedWithNoReply() throws Exception {
        channels.activity(repository, event("comment", ALLOWED).withCommand(ActivityCommand.readByEveryone("reject")), "TEST-elsewhere");

        assertEquals("waiting_approval", store.load(itemId).workflowStatus());
        assertEquals("OPEN", store.load(itemId).gate().state());
        assertEquals(1, refusedOnThePullRequest());
        assertEquals(0, replies());
    }

    private long refusedOnThePullRequest() throws Exception {
        return count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND channel='scm'"
                + " AND outcome='command_refused:command_on_pull_request'", itemId);
    }

    private void saysToSome(long id, String text, Instant at) throws Exception {
        ObjectNode delivery = delivery(id, text, at);
        activity(delivery).put("unrestricted", false);
        intake.on(mapper.writeValueAsString(delivery));
    }

    private ObjectNode delivery(long id, String text, Instant at) throws Exception {
        return mapper.valueToTree(comment(new TicketComment(id, text, ALLOWED, at), "TEST-delivery-" + id));
    }

    private static ObjectNode activity(ObjectNode delivery) {
        return (ObjectNode) delivery.path("signal").path("activity");
    }
}
