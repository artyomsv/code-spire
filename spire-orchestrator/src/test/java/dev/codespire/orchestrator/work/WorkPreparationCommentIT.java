package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** The comment that tells the ticket what was prepared, as the tracker gets it (artyomsv/code-spire#621). */
@QuarkusTest
@TestSecurity(user = "TEST-prepared-admin", roles = "spire-admin")
class WorkPreparationCommentIT extends WorkPreparedFixture {
    @Inject WorkPreparationSweep sweep;
    @Inject WorkSourceEffects effects;
    @Inject BuildDefaults defaults;

    @BeforeEach
    void buildSetup() {
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main"))
                .willReturn(okJson("{\"name\":\"main\",\"commit\":{\"sha\":\"" + "d".repeat(40) + "\"}}")));
        defaults.save(repository, new BuildDefaults.Input(0, "main", "codex", model), "TEST-prepared-admin");
    }

    @Test
    void aPreparationThatWaitsForAnApprovalGivesBothCommands() throws Exception {
        String id = admit("assisted", 91);
        sweep.sweep();
        WorkPreparation prepared = store.load(id).preparation();
        WorkGate gate = store.load(id).gate();

        String body = posted(id, 91);

        String values = " " + gate.id() + " " + gate.generation() + " " + prepared.binding();
        assertTrue(body.contains(prepared.specification().sha256()), body);
        assertTrue(body.contains("```\n/approve" + values + "\n```"), body);
        assertTrue(body.contains("```\n/reject" + values + "\n```"), body);
    }

    @Test
    void anAutomaticPreparationGivesNoCommand() throws Exception {
        String id = admit("autonomous", 92);
        sweep.sweep();
        assertNotNull(store.load(id).preparation());

        String body = posted(id, 92);

        assertTrue(body.startsWith("Prepared by the factory from this ticket."), body);
        assertFalse(body.contains("/approve"), body);
        assertFalse(body.contains("/reject"), body);
    }

    /** The approval covers the agent image, so the ticket names it. */
    @Test
    void aPreparationNamesItsAgentImage() throws Exception {
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                List.of(), null, null, "test-java"), "TEST-prepared-admin");
        String id = admit("assisted", 93);
        sweep.sweep();
        assertEquals("test-java", store.load(id).preparation().toolchain());

        String body = posted(id, 93);

        assertTrue(body.contains(" on " + model + " in the agent image test-java\n"), body);
    }

    private String posted(String id, int number) throws Exception {
        String comments = "/repos/" + scope + "/issues/" + number + "/comments";
        forge.stubFor(get(urlEqualTo(comments + "?per_page=100&page=1")).willReturn(okJson("[]")));
        forge.stubFor(post(urlEqualTo(comments)).willReturn(okJson("{\"id\":70999}")));
        assertTrue(effects.dispatch(onlyEffect(id)));
        return mapper.readTree(forge.findAll(postRequestedFor(urlEqualTo(comments))).getFirst().getBodyAsString()).path("body").asText();
    }

    private UUID onlyEffect(String id) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT effect_id FROM work_tracker_outbox WHERE work_item_id=?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "the comment is queued");
                UUID effect = rs.getObject(1, UUID.class);
                assertFalse(rs.next(), "one comment for one preparation");
                return effect;
            }
        }
    }
}
