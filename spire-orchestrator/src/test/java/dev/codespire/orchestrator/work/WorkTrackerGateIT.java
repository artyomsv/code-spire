package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.*;
import dev.codespire.contract.work.*;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.worksource.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** The real aggregate, authority reads and PostgreSQL projections; the forge is TEST WireMock. */
@QuarkusTest
class WorkTrackerGateIT extends WorkGateChannelFixture {
    @Test void ordinaryApprovingWordsCannotAnswerAnOtherwiseEligibleGate() throws Exception {
        var gate=planGate();assertTrue(sources.get(source).orElseThrow().allowedActors().contains("900123"));
        assertEquals("OPEN",gate.state());assertEquals(1,gate.generation());
        // Only the missing slash distinguishes this prose from the permitted, fully bound command.
        intake.accept(comment(command(gate).substring(1),"900123","TEST-prose"));
        assertEquals(0,resolved(),"Ordinary approving words must never become a gate answer");
        assertEquals("suspended",store.load(itemId).workflowStatus());
        assertEquals(1,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=?",itemId));
    }
    @Test void explicitTrackerAnswerUsesTheSameGateAndDeduplicatesBeforeTakeover() throws Exception {
        var gate=planGate();var delivery=comment(command(gate),"900123","TEST-answer");
        intake.accept(delivery);assertEquals(1,resolved());
        assertEquals("tracker",transitions.gateFromHistory(itemId,gate.id()).channel());
        assertEquals("900123",transitions.gateFromHistory(itemId,gate.id()).resolver());
        long revision=store.history(itemId).size();intake.accept(delivery);
        assertEquals(revision,store.history(itemId).size());assertNotEquals("suspended",store.load(itemId).workflowStatus());
    }
    @Test void stillAllowedTrackerActorCanRejectAfterAuthorityChange() throws Exception {
        WorkGate gate = planGate();
        allowAnotherActor();
        var delivery = comment(command(gate).replace("/approve", "/reject"), "900123", "TEST-reject");
        intake.accept(delivery);
        intake.accept(delivery);
        assertEquals(1, resolved());
        WorkItemEvent item = store.load(itemId);
        assertEquals("stopped", item.workflowStatus());
        assertEquals("REJECTED", item.gate().state());
        assertEquals("tracker", item.gate().channel());
        assertEquals("900123", item.gate().resolver());
    }
    @Test void trackerAnswerCannotBorrowAnotherSourcesMembership() throws Exception {
        var gate=planGate();intake.accept(comment(command(gate),"900456","TEST-outsider"));
        assertEquals(0,resolved());assertEquals("suspended",store.load(itemId).workflowStatus());
    }
    @Test void staleGenerationCannotAnswer() throws Exception {
        var gate=planGate();intake.accept(comment(command(gate).replace(" 1 "," 2 "),"900123","TEST-old-generation"));
        assertEquals(0,resolved());assertEquals("suspended",store.load(itemId).workflowStatus());
    }
    @Test void anotherArtifactCannotAnswer() throws Exception {
        var gate=planGate();intake.accept(comment(command(gate).replace(" -"," "+"d".repeat(64)),"900123","TEST-other-artifact"));
        assertEquals(0,resolved());assertEquals("suspended",store.load(itemId).workflowStatus());
    }
    @Test void recordedTrackerIdentityDoesNotTakeOverAfterRotation() throws Exception {
        execute("UPDATE scm_provider SET bot_account_id='900001' WHERE id=?",account);planGate();
        assertEquals("900001",store.load(itemId).control().trackerActor());
        execute("UPDATE scm_provider SET bot_account_id='900999' WHERE id=?",account);
        intake.accept(comment("TEST status update","900001","TEST-old-tracker-bot"));
        assertEquals("waiting_approval",store.load(itemId).workflowStatus());
    }
    @Test void scmIdentityCannotImpersonateTheRecordedTrackerIdentity() throws Exception {
        planGate();var item=store.load(itemId);append(item.controlled(new WorkControl(null,null,null,"900123",null,null,null,null,"900001")));
        intake.accept(comment("TEST human comment","900123","TEST-different-namespace"));
        assertEquals("suspended",store.load(itemId).workflowStatus());
    }

}
