package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.orchestrator.work.WorkPolicyRegistry.Input;
import dev.codespire.orchestrator.work.WorkPolicyRegistry.Pin;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
@TestSecurity(user = "TEST-policy-admin", roles = "spire-admin")
class WorkPolicySaveIT extends WorkGateEvidenceFixture {
    @Test void unchangedSaveKeepsTheOriginalGateAnswerableAfterAScan() throws Exception {
        WorkGate gate = open().gate();
        long revision = gate.policyRevision();
        Input same = new Input(revision, new Pin(ceiling.id(), 1), Map.of(LABEL, new Pin(requested.id(), 1)));
        given().contentType("application/json").body(same).put(pathForPolicy())
                .then().statusCode(200).body("revision", is(Math.toIntExact(revision)));
        assertEquals(revision, policies.get(repository).revision());
        scan(gate);
        approve(gate);
    }

    @Test void identicalValuesDoNotBypassTheExpectedRevision() {
        Pin pin = new Pin(profile, 1);
        Input stale = new Input(0, pin, Map.of(LABEL, pin));
        given().contentType("application/json").body(stale).put(pathForPolicy())
                .then().statusCode(400).body(is("Policy changed; reload it"));
        assertEquals(1, policies.get(repository).revision());
    }

    private String pathForPolicy() {
        return "/api/work-policy/repositories/" + repository;
    }
}
