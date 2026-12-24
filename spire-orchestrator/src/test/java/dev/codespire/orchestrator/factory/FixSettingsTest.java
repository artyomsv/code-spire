package dev.codespire.orchestrator.factory;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.attention.AttentionQueries;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A repository's {@code /fix} switch: what is stored, what is refused by name, and the attention row of one that cannot run. */
@QuarkusTest
@TestSecurity(user = "TEST-fix-admin", roles = "spire-admin")
class FixSettingsTest {

    @Inject
    FixSettings settings;

    @Inject
    AttentionQueries attention;

    @Inject
    RepositoryRegistry repositories;

    @Inject
    DataSource dataSource;

    private UUID repository;
    private String slug;

    @BeforeEach
    void aRepository() {
        slug = "TEST-repo-" + UUID.randomUUID().toString().substring(0, 8);
        repository = repositories.create(new RepositoryInput("github", "https://forge.example.test", "TEST-fix", slug,
                true, null, null)).id();
    }

    /** The build setup goes first; the switch's own row goes with its repository, so no other suite finds its attention row. */
    @AfterEach
    void cleanUp() throws SQLException {
        execute("DELETE FROM repository_build_defaults WHERE repository_id = ?");
        execute("DELETE FROM repository WHERE id = ?");
    }

    private void execute(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, repository);
            ps.executeUpdate();
        }
    }

    private FixSettings.Settings save(long revision, Boolean enabled) {
        return settings.save(repository, new FixSettings.Input(revision, enabled), "TEST-operator");
    }

    private String refusal(UUID target, FixSettings.Input input, String subject) {
        return assertThrows(FixSettings.Refused.class, () -> settings.save(target, input, subject)).reason();
    }

    private List<AttentionView> rows() {
        return attention.collect().stream()
                .filter(row -> FixAttentionRows.CODE.equals(row.code()) && ("TEST-fix/" + slug).equals(row.subject())).toList();
    }

    @Test
    void aRepositoryWithNoRowIsOff() {
        assertEquals(0, settings.get(repository).revision());
        assertFalse(settings.get(repository).enabled());
    }

    @Test
    void theSwitchTurnsOnAndOff() {
        assertTrue(save(0, true).enabled());
        assertFalse(save(1, false).enabled());
        assertFalse(settings.get(repository).enabled());
        assertEquals(2, settings.get(repository).revision());
        assertEquals("TEST-operator", settings.get(repository).updatedBy());
    }

    @Test
    void eachBadInputIsRefusedByName() {
        assertEquals("fix_settings_required", refusal(repository, null, "TEST-operator"));
        assertEquals("fix_setting_invalid", refusal(repository, new FixSettings.Input(0, null), "TEST-operator"));
        assertEquals("operator_identity_required", refusal(repository, new FixSettings.Input(0, true), " "));
        assertEquals("repository_unknown", refusal(UUID.randomUUID(), new FixSettings.Input(0, true), "TEST-operator"));
        assertEquals(0, settings.get(repository).revision());
    }

    @Test
    void aStaleSaveIsRefused() {
        save(0, true);

        assertEquals("fix_settings_changed", refusal(repository, new FixSettings.Input(0, false), "TEST-operator"));
        assertTrue(settings.get(repository).enabled());
    }

    /** On with no build setup: the save is taken, and both the screen and the panel say what is missing. */
    @Test
    void onWithNoBuildSetupIsSaidOnTheScreenAndOnThePanel() throws SQLException {
        assertEquals(List.of(), rows(), "off raises nothing");
        save(0, true);

        assertEquals(1, rows().size());
        AttentionView row = rows().getFirst();
        assertEquals(AttentionView.Severity.WARNING, row.severity());
        assertEquals("/settings/repositories", row.action());
        assertTrue(row.message().contains(FixSentences.NO_BUILD_SETUP), row.message());

        // The next cause takes its place: the setup is there, and no factory account is selected.
        execute("INSERT INTO repository_build_defaults(repository_id, base_branch, harness, model, updated_by)"
                + " VALUES (?, 'main', 'codex', 'TEST-model', 'TEST-operator')");
        assertTrue(rows().getFirst().message().contains(FixSentences.NO_ACCOUNT), rows().getFirst().message());

        save(1, false);
        assertEquals(List.of(), rows(), "switched off, nobody waits for it");
    }

    @Test
    void theApiSavesReadsAndNamesARefusal() {
        String path = "/api/repositories/" + repository + "/factory/fix";
        given().get(path).then().statusCode(200).body("enabled", is(false), "revision", is(0),
                "problem", containsString("no build setup"));
        given().contentType(ContentType.JSON).body(Map.of("expectedRevision", 0, "enabled", true)).put(path).then()
                .statusCode(200).body("enabled", is(true), "revision", is(1), "updatedBy", is("TEST-fix-admin"),
                        "problem", containsString("no build setup"));
        given().contentType(ContentType.JSON).body(Map.of("expectedRevision", 0, "enabled", false)).put(path).then()
                .statusCode(409).body("reason", is("fix_settings_changed"));
        given().contentType(ContentType.JSON).body(Map.of("expectedRevision", 1)).put(path).then().statusCode(400)
                .body("reason", is("fix_setting_invalid"));
        given().get("/api/repositories/" + UUID.randomUUID() + "/factory/fix").then().statusCode(404);
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void aViewerCannotReadOrChangeIt() {
        String path = "/api/repositories/" + repository + "/factory/fix";
        given().get(path).then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("expectedRevision", 0, "enabled", true)).put(path).then().statusCode(403);
    }
}
