package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.WorkSourceDelivery;
import dev.codespire.contract.work.ResolveGate;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.worksource.WorkSourceActivity;
import dev.codespire.worksource.WorkSourceSignal;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLandReplacementChannelsIT extends WorkContinuedLandFixture {
    @Inject WorkGateChannels channels;

    private void comment(String id, String key, String text) {
        Instant later = store.load(id).gate().openedAt().plusSeconds(60);
        clockAt(later);
        WorkSourceRegistry.Source from = sources.get(source).orElseThrow();
        WorkSourceActivity activity = WorkSourceActivity.comment(key, "900123", text).at(later).withoutRestriction();
        WorkSourceSignal signal = new WorkSourceSignal(scope, store.load(id).issue(), null, activity);
        WorkSourceDelivery delivery = new WorkSourceDelivery(repository, source, UUID.randomUUID(), 1, "github",
                forge.baseUrl(), from.repository(), key, signal);
        assertEquals(id, channels.tracker(from, delivery));
        assertEquals(id, channels.tracker(from, delivery));
    }

    @Test
    void trackerNeedsTheNewCommandAndRedeliveryCannotAnswerTwice() throws Exception {
        String id = atLandGate();
        WorkGate old = store.load(id).gate();
        allowAnotherActor();
        openAt(HEAD, "clean", "success");
        comment(id, "70001", WorkGateCommand.line(old, "approve"));
        WorkGate fresh = store.load(id).gate();
        assertNotEquals(old.id(), fresh.id());
        assertEquals("tracker", transitions.gateFromHistory(id, old.id()).channel());
        assertEquals("authority_changed_requires_new_decision",
                WorkItemTransitions.facts(store.history(id)).reversed().get(1).reason());
        comment(id, "70002", "/approve");
        assertEquals(fresh, store.load(id).gate());
        assertEquals(1, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND outcome='command_refused:land_command_must_name'", id));
        comment(id, "70003", WorkGateCommand.line(fresh, "approve"));
        assertEquals("APPROVED", store.load(id).gate().state());
        assertEquals(1, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        assertEquals(0, merges());
    }

    private IntegrationEvent.RepositoryActivity reviewApproval(String id) {
        tip(id, HEAD);
        String approved = """
                {"id":17,"state":"APPROVED","commit_id":"%s","user":{"id":900123,"type":"User"}}
                """.formatted(HEAD);
        forge.stubFor(get(urlEqualTo(pulls() + "/reviews/17")).willReturn(okJson(approved)));
        forge.stubFor(get(urlEqualTo(pulls() + "/reviews?per_page=100&page=1")).willReturn(okJson("[" + approved + "]")));
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/collaborators/TEST-person/permission"))
                .willReturn(okJson("{\"permission\":\"write\",\"user\":{\"id\":900123}}")));
        return new IntegrationEvent.RepositoryActivity(sources.get(source).orElseThrow().repository(), "approval", "900123",
                "refs/heads/" + store.load(id).control().branch(), HEAD, 901, "17", null, false);
    }

    @Test
    void aReviewCanExposeTheConflictButCannotApproveThatHeadAgain() throws Exception {
        String id = atLandGate();
        WorkGate old = store.load(id).gate();
        addUnusedMapping();
        IntegrationEvent.RepositoryActivity activity = reviewApproval(id);
        channels.activity(repository, activity, "TEST-original");
        WorkGate fresh = store.load(id).gate();
        assertNotEquals(old.id(), fresh.id());
        assertEquals("pr_review", transitions.gateFromHistory(id, old.id()).channel());
        channels.activity(repository, activity, "TEST-original");
        channels.activity(repository, activity, "TEST-delayed");
        assertEquals(2, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND channel='scm'", id));
        assertEquals(fresh, store.load(id).gate());
        openAt(HEAD, "blocked", null);
        approve(id);
        land.drain();
        handed(id, "land_blocked");
        assertEquals(200, control.retryLand(new WorkItemControl.LandRequest(id, store.history(id).size(),
                "TEST-admin", "TEST-retry")).status());
        WorkGate retry = store.load(id).gate();
        channels.activity(repository, activity, "TEST-after-retry");
        comment(id, "70004", "/approve");
        ResolveGate delayed = new ResolveGate(retry.id(), retry.version(), "TEST-direct", true, null, "900123",
                ResolveGate.Channel.PR_REVIEW, retry.generation(), HEAD);
        assertEquals("explicit_land_answer_required", transitions.answer(delayed).reason());
        assertEquals(retry, store.load(id).gate());
        assertEquals(0, merges());
    }

    @Test
    void permissionLostAfterTheChannelReadCannotReplaceTheGate() throws Exception {
        String id = atLandGate();
        WorkGate old = store.load(id).gate();
        addUnusedMapping();
        reviewApproval(id);
        WorkItemTransitions.Measured measured = new WorkItemTransitions.Measured(sources.get(source).orElseThrow(), 0);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/collaborators/TEST-person/permission"))
                .willReturn(okJson("{\"permission\":\"read\",\"user\":{\"id\":900123}}")));
        ResolveGate delayed = new ResolveGate(old.id(), old.version(), "TEST-permission", true, null, "900123",
                ResolveGate.Channel.PR_REVIEW, old.generation(), HEAD);
        assertEquals(403, transitions.answer(delayed, measured).status());
        assertEquals(old, store.load(id).gate());
    }

    @Test
    void aDeniedReviewerCannotReplaceTheGate() throws Exception {
        String id = atLandGate();
        WorkGate old = store.load(id).gate();
        addUnusedMapping();
        IntegrationEvent.RepositoryActivity activity = reviewApproval(id);
        WorkItemTransitions.Measured measured = new WorkItemTransitions.Measured(sources.get(source).orElseThrow(), 0);
        executeWith("INSERT INTO repository_fix_actor(repository_id,actor_id,effect) VALUES (?,?,'DENY')", repository, "900123");
        channels.activity(repository, activity, "TEST-denied");
        ResolveGate delayed = new ResolveGate(old.id(), old.version(), "TEST-override", true, null, "900123",
                ResolveGate.Channel.PR_REVIEW, old.generation(), HEAD);
        assertEquals("authority_changed_during_read", transitions.answer(delayed, measured).reason());
        assertEquals(old, store.load(id).gate());
    }
}
