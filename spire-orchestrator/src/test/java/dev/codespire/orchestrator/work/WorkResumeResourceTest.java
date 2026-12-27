package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.event.EventEnvelope;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkResumeResourceTest extends WorkStepsFixture {
    private static final String PATH = "/api/work-items/{id}/resume-preview";
    @Inject WorkItemControl control;

    @Test @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void viewerIsRefusedBeforeLookup() {
        given().get(PATH, "TEST-item").then().statusCode(403);
        given().contentType("application/json").body("{}").post("/api/work-items/TEST-item/resume").then().statusCode(403);
    }

    @Test @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void activeItemIsNotPreviewed() throws Exception {
        String id = building("autonomous", 281, 2);
        given().get(PATH, id).then().statusCode(409);
    }

    @Test @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void previewLeavesSuspensionAndRunCountAlone() throws Exception {
        String id = building("autonomous", 282, 4);
        passStep(id, "1".repeat(40), "TEST-first");
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        List<EventEnvelope> before = store.history(id);
        long runs = runCount(id);
        JsonNode result = readPreview(id);
        assertEquals(before.size(), result.path("revision").asLong());
        assertEquals(2, result.at("/retry/step").asInt());
        assertEquals(4, result.at("/retry/total").asInt());
        assertEquals(heldCommands.getFirst().runId(), result.at("/retry/checkpointRun").asText());
        assertEquals(2, result.at("/runs/spent").asInt());
        assertEquals(5, result.at("/runs/maxRunsPerItem").asInt());
        assertEquals(3, result.at("/runs/remaining").asInt());
        assertEquals(HEAD, result.at("/targets/configuredBase/head").asText());
        assertEquals("1".repeat(40), result.at("/choices/0/startHead").asText());
        assertChoices(result.path("choices"));
        assertEquals(0, result.at("/repairs/spent").asInt(-1));
        assertEquals(15, result.at("/repairs/maximum").asInt());
        assertEquals(result, readPreview(id));
        assertEquals(64, result.path("binding").asText().length());
        stubTicket("autonomous", 282, "TEST-edited ticket");
        assertNotEquals(result.path("binding"), readPreview(id).path("binding"));
        assertEquals(before, store.history(id));
        assertEquals(runs, runCount(id));
        assertEquals("suspended", store.load(id).workflowStatus());
    }

    private void assertChoices(JsonNode choices) {
        assertEquals(3, choices.size());
        for (JsonNode choice : choices) assertEquals(4, choice.path("effects").size(), choice.toString());
        assertTrue(choices.at("/0/effects/3/text").asText().startsWith("Only the interrupted build runs again"));
        assertEquals("KEEP", choices.at("/1/effects/0/kind").asText());
        assertEquals("PLAN", choices.at("/2/effects/0/aspect").asText());
        assertEquals("REMOVE", choices.at("/2/effects/0/kind").asText());
        assertEquals("None to close", choices.at("/2/effects/2/text").asText());
        assertTrue(choices.at("/0/available").asBoolean(), choices.toString());
        assertFalse(choices.at("/1/available").asBoolean(true));
        assertEquals("maxRunsPerItem", choices.at("/1/refusals/0").asText());
        assertTrue(choices.at("/2/available").asBoolean(), choices.toString());
        assertEquals("START_OVER", choices.at("/2/choice").asText());
        assertEquals("CONTINUE", choices.at("/0/choice").asText());
        assertEquals(3, choices.at("/0/builds/minimum").asInt());
        assertFalse(choices.at("/0/builds/shortfall").asBoolean(true));
        assertEquals(4, choices.at("/1/builds/minimum").asInt());
        assertTrue(choices.at("/1/builds/shortfall").asBoolean());
        assertEquals(HEAD, choices.at("/1/startHead").asText());
        assertEquals(0, choices.at("/2/builds/immediate").asInt(-1));
        assertNull(choices.at("/2/builds/minimum").numberValue());
        assertEquals(choices.at("/0/generation").asLong() + 1, choices.at("/2/generation").asLong());
    }

    @Test @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void capabilitiesAreObservedOnEveryPreview() throws Exception {
        String id = building("autonomous", 283, 1);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        JsonNode before = readPreview(id);
        assertFalse(before.at("/choices/2/refusals").toString().contains("spec_capability_unavailable"));
        publicationSupported = false;
        JsonNode after = readPreview(id);
        assertTrue(after.at("/choices/2/refusals").toString().contains("spec_capability_unavailable"));
        assertTrue(after.at("/choices/0/refusals").toString().contains("build_capability_unavailable"));
        assertNotEquals(before.path("binding"), after.path("binding"));
    }

    @Test @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void updatedBaseDoesNotBecomeTheInterruptedStepsStartHead() throws Exception {
        String id = building("autonomous", 284, 2);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        String changed = "c".repeat(40);
        String response = mapper.createObjectNode().put("name", "main")
                .set("commit", mapper.createObjectNode().put("sha", changed)).toString();
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main")).willReturn(okJson(response)));
        JsonNode result = readPreview(id);
        assertEquals(HEAD, result.at("/choices/0/startHead").asText());
        assertTrue(result.at("/choices/0/refusals").toString().contains("prepared_base_changed"));
        assertEquals(changed, result.at("/choices/1/startHead").asText());
        assertEquals(changed, result.at("/choices/2/startHead").asText());
        assertNull(result.at("/targets/workBranch/head").textValue());
    }

    @Test @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void suspendedPostRequiresAnExplicitSupportedChoice() throws Exception {
        String id = building("autonomous", 285, 2);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        var before = store.history(id);
        String url = "/api/work-items/" + id + "/resume";
        var valid = mapper.createObjectNode().put("expectedRevision", before.size()).put("choice", "CONTINUE")
                .put("binding", readPreview(id).path("binding").asText()).put("note", "TEST-note");
        for (String key : List.of("choice", "expectedRevision", "binding", "note")) {
            var missing = valid.deepCopy();
            missing.remove(key);
            given().contentType("application/json").body(missing.toString()).post(url).then().statusCode(400);
        }
        for (var bad : List.of(valid.deepCopy().put("choice", "UNKNOWN"), valid.deepCopy().put("note", "  "),
                valid.deepCopy().put("readmit", true), valid.deepCopy().put("regenerate", true))) {
            given().contentType("application/json").body(bad.toString()).post(url).then().statusCode(400);
        }
        assertEquals(before, store.history(id));
        publicationSupported = false;
        given().contentType("application/json").body(valid.deepCopy().put("choice", "START_OVER").toString())
                .post(url).then().statusCode(409);
        assertEquals(before, store.history(id));
    }

    private JsonNode readPreview(String id) throws Exception {
        return mapper.readTree(given().get(PATH, id).then().statusCode(200)
                .header("Cache-Control", "no-store").extract().asString());
    }
}
