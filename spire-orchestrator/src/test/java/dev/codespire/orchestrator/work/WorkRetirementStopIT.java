package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkRunBinding;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-stop-admin", roles = "spire-admin")
class WorkRetirementStopIT extends WorkStopFixture {
    @Test void deletedIssueStaysRetiredAfterStop() throws Exception {
        stoppedRetirement("deleted", "Confirmed issue deletion");
    }

    @Test void transferredIssueStaysRetiredAfterStop() throws Exception {
        stoppedRetirement("transferred", "Confirmed issue transfer");
    }

    private void stoppedRetirement(String action, String evidence) throws Exception {
        assertEquals(itemId, intake.accept(signed("900123")));
        var row = sources.get(source).orElseThrow();
        var observed = WorkEvidence.collect(() -> sources.client(row), issue, null);
        assertNull(observed.failure());
        var prepared = preparation("TEST-admin");
        var beforeRetirement = transitions.observe(store.load(itemId));
        assertEquals(itemId, intake.accept(signed("900123", action)));
        assertEquals("retired", store.load(itemId).workflowStatus());
        forge.resetRequests();
        stop(itemId).statusCode(200);
        var view = resource.get(itemId);
        assertEquals("stopped", view.workflowStatus());
        var events = view.events();
        var retirement = events.get(events.size() - 2);
        assertEquals("WORK_ITEM_RETIRED", retirement.type());
        assertEquals(evidence, retirement.note());
        assertEquals("WORK_ITEM_STOPPED", events.getLast().type());
        assertEquals("TEST-stop-admin", events.getLast().operator());
        assertEquals("TEST-stop", events.getLast().note());
        assertEquals(retirement.generation(), view.generation());

        String url = "/api/work-items/" + itemId;
        for (var command : List.of(new WorkItemResource.Resume(view.revision(), false),
                new WorkItemResource.Resume(view.revision(), true),
                new WorkItemResource.Resume(view.revision(), true, null, true))) {
            given().contentType("application/json").body(command).post(url + "/resume").then().statusCode(409);
        }
        given().contentType("application/json").queryParam("expectedRevision", view.revision())
                .post(url + "/preparation/compose").then().statusCode(409).body("reason", is("preparation_unavailable"));
        // Also exercise the locked decision directly with evidence captured before retirement.
        assertEquals("readmission_unavailable", transitions.advance(itemId, view.revision(), beforeRetirement, true, null).reason());
        assertEquals("preparation_unavailable", transitions.prepare(itemId, view.revision(), prepared).reason());
        assertEquals(itemId, intake.accept(signed("900123")));
        control.retire(itemId, "TEST-late-retirement", "TEST-duplicate");
        assertTrue(forge.getAllServeEvents().isEmpty());

        // A read begun before retirement and two stale listings after it must all leave the same stream.
        store.reconcile(row, policies.get(repository).revision(), observed, "TEST-in-flight");
        String listing = "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=1";
        forge.stubFor(get(urlEqualTo(listing)).willReturn(okJson(mapper.createArrayNode().add(ticket()).toString())));
        assertTrue(scanner.scan(source));
        assertTrue(scanner.scan(source));
        forge.verify(2, getRequestedFor(urlEqualTo(listing)));
        forge.verify(0, getRequestedFor(urlEqualTo(path)));
        assertEquals(events, resource.get(itemId).events());
    }

    @Test void ordinaryStopStillAllowsExplicitReadmission() throws Exception {
        String id = admit("autonomous", 82);
        long generation = store.load(id).generation();
        stop(id).statusCode(200);
        given().contentType("application/json").body(new WorkItemResource.Resume(store.history(id).size(), true))
                .post("/api/work-items/" + id + "/resume").then().statusCode(200);
        assertEquals(generation + 1, store.load(id).generation());
    }

}
