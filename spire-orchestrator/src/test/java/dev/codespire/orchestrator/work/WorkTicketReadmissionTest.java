package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import dev.codespire.worksource.*;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@io.quarkus.test.security.TestSecurity(user="TEST-operator",roles="spire-admin")
class WorkTicketReadmissionTest extends WorkTicketClosureFixture {
    @jakarta.inject.Inject WorkPhaseProgression phases;

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = WorkRestart.Mode.class, names = {"READMIT", "REGENERATE"})
    void aNewerCloseInvalidatesAnOpenReadEvenWithoutAWorkflowChange(WorkRestart.Mode mode) throws Exception {
        plan("stopped", "gate_expired");
        assertTrue(close(before()));
        var pin = allowSpend();
        policies.save(repository, new WorkPolicyRegistry.Input(2, pin, Map.of(LABEL, pin)));
        var history = store.history(itemId);
        var item = store.load(itemId);
        var request = new WorkRestart.Request(item, mode, Map.of(), closure.lastClose(itemId));
        var observed = selections.observe(item);
        assertEquals(WorkTicket.State.OPEN, observed.evidence().state());
        assertFalse(close(before()));
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", itemId));
        var result = phases.advance(new WorkPhaseProgression.Command(itemId, history.size(), observed, null, request));
        assertEquals("readmission_requires_open_ticket", result.reason());
        assertEquals(history, store.history(itemId));
        readmit(history.size(), Mode.valueOf(mode.name()), 200);
    }

    private enum Mode { READMIT, REGENERATE }

    private void readmit(int revision, Mode mode, int status) {
        given().contentType("application/json")
                .body(Map.of("expectedRevision", revision, "readmit", true, "regenerate", mode == Mode.REGENERATE))
                .post("/api/work-items/{id}/resume", itemId).then().statusCode(status);
    }

    @Test
    @io.quarkus.test.security.TestSecurity(user="TEST-viewer", roles="spire-viewer")
    void viewerCannotReadmitEitherWay() throws Exception {
        plan("awaiting_input", "plan_invalid");
        assertTrue(close(before()));
        var history = store.history(itemId);
        forge.resetRequests();
        readmit(history.size(), Mode.READMIT, 403);
        readmit(history.size(), Mode.REGENERATE, 403);
        assertTrue(forge.getAllServeEvents().isEmpty());
        assertEquals(history, store.history(itemId));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(Mode.class)
    void invalidReadsAndUnadmittedPoliciesLeaveHistoryIntact(Mode mode) throws Exception {
        plan("stopped", "gate_expired");
        assertTrue(close(before()));
        var history = store.history(itemId);
        int revision = history.size();
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("state", "closed").toString())));
        readmit(revision, mode, 409);
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("state", "TEST-unknown").toString())));
        readmit(revision, mode, 409);
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("id", 50002).toString())));
        readmit(revision, mode, 503);
        forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(503)));
        readmit(revision, mode, 503);
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString())));
        forge.stubFor(get(urlEqualTo(path + "/timeline?per_page=100&page=1")).willReturn(aResponse().withStatus(503)));
        readmit(revision, mode, 503);
        audit("900123");
        readmit(revision - 1, mode, 409);
        readmit(revision, mode, 409); // The old profile has no spend authority.
        var pin = allowSpend();
        readmit(revision, mode, 409);
        policies.save(repository, new WorkPolicyRegistry.Input(2, pin, Map.of(LABEL, pin)));
        intake.reconcile(sources.get(source).orElseThrow(), issue, null, "TEST-reopened");
        assertEquals(409, selections.resume(itemId, revision, false).status());
        var observed = selections.observe(store.load(itemId));
        assertEquals(409, selections.advance(itemId, revision, observed, true, null).status());
        assertEquals(history, store.history(itemId));
    }

    private WorkPolicyRegistry.Pin allowSpend() {
        var old = policies.get(repository).ceiling();
        policies.createVersion(new WorkPolicy.Profile(profile, old.name(), 2, old.precedence(), old.modes(),
                new WorkPolicyLimits(3600, 5, 10, 7200, 100000, 100, Set.of())));
        var pin = new WorkPolicyRegistry.Pin(profile, 2);
        policies.save(repository, new WorkPolicyRegistry.Input(1, pin, Map.of()));
        return pin;
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(Mode.class)
    void stoppedBeforeScanStillRequiresOpen(Mode mode) throws Exception {
        plan("stopped", "gate_expired");
        var history = store.history(itemId);
        for (String state : List.of("closed", "unknown")) {
            forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().put("state", state).toString())));
            readmit(history.size(), mode, 409);
            assertEquals(history, store.history(itemId));
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(Mode.class)
    void onlyFreshOpenAdmissionStartsOneGenerationUnderCurrentPolicy(Mode mode) throws Exception {
        var prior = plan("stopped", "gate_expired");
        assertTrue(close(before()));
        var history = store.history(itemId);
        int revision = history.size();
        var pin = allowSpend();
        policies.save(repository, new WorkPolicyRegistry.Input(2, pin, Map.of(LABEL, pin)));
        readmit(revision, mode, 200);
        var next = store.load(itemId);
        assertEquals(prior.generation() + 1, next.generation());
        assertEquals(2, next.admittedProfile().version());
        assertEquals(3, next.policyRevision());
        assertEquals("specification_to_write", next.reason());
        assertEquals(history, store.history(itemId).subList(0, revision));
        readmit(revision, mode, 409);
        assertEquals(1, WorkItemTransitions.facts(store.history(itemId)).stream()
                .filter(item -> "READMITTED".equals(item.milestone())).count());
    }
}
