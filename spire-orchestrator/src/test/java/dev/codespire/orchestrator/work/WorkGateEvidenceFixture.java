package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkGateEvidenceFixture extends WorkPolicyFixture {
    WorkItemEvent open() throws Exception {
        configureClamp();
        WorkItemEvent running = startSpecification();
        assertEquals(200, transitions.complete(itemId, completed(running)).status());
        WorkItemEvent item = store.load(itemId);
        assertEquals("plan", item.phase());
        assertEquals("OPEN", item.gate().state());
        return item;
    }

    void scan(WorkGate gate) {
        assertEquals(itemId, intake.reconcile(sources.get(source).orElseThrow(), issue, null, "TEST-scan-" + UUID.randomUUID()));
        assertEquals(gate, store.load(itemId).gate());
    }

    void approve(WorkGate gate) {
        given().contentType("application/json").body(new WorkGateResource.Answer(gate.version(), "TEST-answer", true, "TEST-note"))
                .post("/api/approvals/" + gate.id() + "/answer").then().statusCode(200);
        assertEquals("APPROVED", transitions.gateFromHistory(itemId, gate.id()).state());
        assertEquals("active", store.load(itemId).workflowStatus());
    }

    void refused(WorkGate gate, String reason) throws Exception {
        given().contentType("application/json").body(new WorkGateResource.Answer(gate.version(), "TEST-answer", true, "TEST-note"))
                .post("/api/approvals/" + gate.id() + "/answer").then().statusCode(409).body("reason", is(reason));
        WorkItemEvent item = store.load(itemId);
        assertEquals(reason, item.reason());
        assertEquals("SUPERSEDED", item.gate().state());
        assertFalse(item.progress().reserved());
        assertEquals(1, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", itemId));
    }

    void append(WorkItemEvent item) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                store.appendDecision(c, store.history(itemId), item, "TEST-event");
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

}
