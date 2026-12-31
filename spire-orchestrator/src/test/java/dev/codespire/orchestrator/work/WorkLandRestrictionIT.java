package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.util.List;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLandRestrictionIT extends WorkLandRetryFixture {
    enum Restriction { OFF, NO_PROFILE, AUTOMATIC }

    private void restricted(String id, String reason) throws Exception {
        WorkItemEvent before = store.load(id);
        WorkGate gate = before.gate();
        int size = store.history(id).size();
        WorkItemTransitions.Outcome result = transitions.answer(gate.id(), gate.version(), "TEST-stale", true, null, "TEST-admin");
        assertEquals(409, result.status());
        assertEquals(reason, result.reason());
        List<WorkItemEvent> facts = WorkItemTransitions.facts(store.history(id));
        assertEquals("GATE_SUPERSEDED", facts.get(size).milestone());
        assertEquals(reason, facts.get(size).reason());
        assertEquals("SUPERSEDED", transitions.gateFromHistory(id, gate.id()).state());
        WorkItemEvent wait = facts.getLast();
        assertEquals("LAND_HANDED", wait.milestone());
        assertEquals("land_policy_changed", wait.reason());
        assertTrue(WorkItemLifecycle.landHandedOver(wait));
        assertNull(wait.gate());
        assertFalse(wait.progress().reserved());
        assertEquals(before.progress().execution(), wait.progress().execution());
        assertEquals(policies.get(repository).revision(), wait.policyRevision());
        assertTrue(resource.get(id).land().handedOver());
        assertTrue(resource.get(id).land().stoppable());
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        assertEquals(0, merges());
    }

    @ParameterizedTest @EnumSource(Restriction.class)
    void restrictedAnswerWaitsForPermissionAndFreshConsent(Restriction restriction) throws Exception {
        String id = restrict(restriction);
        WorkGate old = store.load(id).gate();
        openAt(HEAD, "clean", "success");
        restricted(id, restriction == Restriction.NO_PROFILE
                ? "labels_changed_requires_new_decision" : "policy_changed_requires_new_decision");
        WorkPolicy.Selection selection = store.load(id).policy();
        if (restriction == Restriction.NO_PROFILE) assertNull(selection.selected());
        else assertEquals(restriction == Restriction.OFF ? "off" : "auto_if_green", selection.effective().get(WorkPolicy.Phase.LAND));
        int revision = store.history(id).size();
        retry(id, "TEST-still restricted").statusCode(409).body("reason", is("retry_land_unavailable"));
        assertEquals(revision, store.history(id).size());
        restore(restriction);
        openAt(MOVED, "clean", "success");
        retry(id, "TEST-moved").statusCode(409).body("reason", is("land_head_moved"));
        openAt(HEAD, "clean", "success");
        retry(id, "TEST-restored").statusCode(200);
        command(id, "retry-land", revision, "TEST-repeat").statusCode(409);
        WorkGate fresh = store.load(id).gate();
        assertEquals("LAND_RETRY_REQUESTED", store.load(id).milestone());
        assertNotEquals(old.id(), fresh.id());
        assertEquals(HEAD, fresh.artifact());
        assertEquals("OPEN", fresh.state());
        assertEquals(policies.get(repository).revision(), fresh.policyRevision());
        assertTrue(WorkContinuedLand.isExplicitAnswerRequired(store.history(id)));
        land.drain();
        assertEquals(0, merges());
        assertEquals(1, runCount(id));
    }

    @Test void retryCannotIgnoreChangedPreparationOrAnUnconfirmedMerge() throws Exception {
        String id = handedBlocked();
        int revision = store.history(id).size();
        stubArtifact(71, 57001, "TEST-edited");
        retry(id, "TEST-edited").statusCode(409).body("reason", is("artifacts_changed"));
        stubArtifact(71, 57001, specification);
        executeWith("INSERT INTO work_land_observation(work_item_id,generation,pr_number,delivery_id,reason) VALUES (?,?,901,?,?)",
                id, store.load(id).generation(), "TEST-merge", "merge_not_confirmed");
        retry(id, "TEST-unconfirmed").statusCode(409).body("reason", is("readmission_merge_unconfirmed"));
        assertEquals(revision, store.history(id).size());
    }

    @Test void failedReadKeepsTheDecisionAndStopEndsTheHandOff() throws Exception {
        String id = atLandGate();
        WorkGate gate = store.load(id).gate();
        saveCeiling("suggest");
        openAt(HEAD, "clean", "success");
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/61")).willReturn(serverError()));
        assertEquals(503, transitions.answer(gate.id(), gate.version(), "TEST-read", true, null, "TEST-admin").status());
        assertEquals(gate, store.load(id).gate());
        ticketLabels(61, "TEST-autonomous-land");
        restricted(id, "policy_changed_requires_new_decision");
        stop(id, "TEST-leave open").statusCode(200);
        assertEquals("LAND_STOPPED", store.load(id).milestone());
        assertEquals(0, merges());
    }

    @Test void continuedAutomaticLandStillRequiresAnAnswerAfterPermissionReturns() throws Exception {
        String id = delivered(61, "autonomous");
        reviewResult(id);
        observer.advance(id);
        continueLand(id, HEAD);
        saveCeiling("suggest");
        restricted(id, "policy_changed_requires_new_decision");
        saveCeiling("autonomous");
        retry(id, "TEST-continued").statusCode(200);
        assertEquals("auto_if_green", store.load(id).policy().effective().get(WorkPolicy.Phase.LAND));
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        assertEquals(0, merges());
    }

    private String restrict(Restriction restriction) throws Exception {
        String id;
        if (restriction == Restriction.AUTOMATIC) {
            // Admit automatic land, then require a decision only while entering land.
            id = delivered(61, "autonomous");
            saveCeiling("autonomous-land");
            reviewResult(id);
            observer.advance(id);
            saveCeiling("autonomous");
        } else {
            id = atLandGate();
            if (restriction == Restriction.OFF) saveCeiling("suggest");
            else ticketLabels(61);
        }
        return id;
    }

    private void restore(Restriction restriction) throws Exception {
        switch (restriction) {
            case OFF -> saveCeiling("autonomous");
            case NO_PROFILE -> ticketLabels(61, "TEST-autonomous-land");
            case AUTOMATIC -> saveCeiling("autonomous-land");
        }
    }

    @Test
    void staleRetryPrecedesAnUnavailablePullRequestRead() throws Exception {
        String id = handedBlocked();
        int revision = store.history(id).size();
        WorkItemEvent handed = store.load(id);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(serverError()));
        command(id, "retry-land", revision - 1, "TEST-old").statusCode(409).body("reason", is("work_item_changed"));
        command(id, "retry-land", revision, "TEST-current").statusCode(503).body("reason", is("retry_land_head_unavailable"));
        assertEquals(revision, store.history(id).size());
        assertEquals(handed, store.load(id));
    }
}
