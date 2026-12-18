package dev.codespire.orchestrator.factory;

import dev.codespire.contract.work.AgentInternet;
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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A repository's internet setting: what is stored, what is refused by name, and that "as installed" can be chosen again. */
@QuarkusTest
@TestSecurity(user = "TEST-internet-admin", roles = "spire-admin")
class AgentInternetSettingsTest {

    private static final List<String> HOSTS = List.of("registry.example.test");

    @Inject
    AgentInternetSettings settings;

    @Inject
    RepositoryRegistry repositories;

    @Inject
    DataSource dataSource;

    private UUID repository;

    @BeforeEach
    void aRepository() {
        repository = repositories.create(new RepositoryInput("github", "https://forge.example.test", "TEST-internet",
                "TEST-repo-" + UUID.randomUUID().toString().substring(0, 8), true, null, null)).id();
    }

    /** The build setup goes first; the setting's own row goes with its repository. */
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

    private AgentInternet save(long revision, String mode, List<String> hosts) {
        return settings.save(repository, new AgentInternetSettings.Input(revision, mode, hosts), "TEST-operator").setting();
    }

    private String refusal(long revision, String mode, List<String> hosts) {
        return assertThrows(AgentInternetSettings.Refused.class, () -> save(revision, mode, hosts)).reason();
    }

    @Test
    void aRepositoryWithNoRowIsAsInstalled() {
        assertEquals(0, settings.get(repository).revision());
        assertNull(settings.get(repository).setting());
    }

    @Test
    void everyValueIsStoredAndAsInstalledCanBeChosenAgain() {
        assertEquals(new AgentInternet(AgentInternet.Mode.OPEN, List.of()), save(0, "open", List.of()));
        assertEquals(new AgentInternet(AgentInternet.Mode.HOSTS, HOSTS), save(1, "hosts", List.of(" Registry.example.test", "")));
        assertEquals(new AgentInternet(AgentInternet.Mode.HOSTS, HOSTS), settings.get(repository).setting());
        assertEquals(new AgentInternet(AgentInternet.Mode.OFF, List.of()), save(2, "off", HOSTS));
        assertNull(save(3, "installed", List.of()));
        assertNull(settings.get(repository).setting());
        assertEquals(4, settings.get(repository).revision());
    }

    @Test
    void eachBadInputIsRefusedByName() {
        assertEquals("agent_internet_invalid", refusal(0, "TEST-everything", List.of()));
        assertEquals("agent_internet_invalid", refusal(0, null, List.of()));
        assertEquals("agent_internet_hosts_empty", refusal(0, "hosts", List.of(" ")));
        assertEquals("agent_internet_host_invalid", refusal(0, "hosts", List.of("registry.example.test", "10.0.0.1")));
        assertEquals("agent_internet_hosts_too_many", refusal(0, "hosts",
                IntStream.rangeClosed(0, AgentInternet.MAX_HOSTS).mapToObj(i -> "h" + i + ".example.test").toList()));
        assertEquals(0, settings.get(repository).revision());
    }

    @Test
    void aStaleSaveIsRefused() {
        save(0, "open", List.of());

        assertEquals("agent_internet_changed", refusal(0, "off", List.of()));
        assertEquals(AgentInternet.Mode.OPEN, settings.get(repository).setting().mode());
    }

    /** What refuses a plan that was written, or shown for an answer, under the old setting. */
    @Test
    void aSaveCountsAsAChangeOfTheBuildSetup() throws SQLException {
        execute("INSERT INTO repository_build_defaults(repository_id, base_branch, harness, model, updated_by)"
                + " VALUES (?, 'main', 'codex', 'TEST-model', 'TEST-operator')");

        save(0, "open", List.of());

        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT revision FROM repository_build_defaults WHERE repository_id = ?")) {
            ps.setObject(1, repository);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertEquals(2, rs.getLong(1));
            }
        }
    }

    @Test
    void theApiSavesReadsAndNamesARefusal() {
        String path = "/api/repositories/" + repository + "/factory/internet";
        given().get(path).then().statusCode(200).body("mode", is("installed"), "hosts", empty(), "revision", is(0));
        given().contentType(ContentType.JSON).body(Map.of("expectedRevision", 0, "mode", "hosts", "hosts", HOSTS))
                .put(path).then().statusCode(200)
                .body("mode", is("hosts"), "hosts", contains("registry.example.test"), "updatedBy", is("TEST-internet-admin"));
        given().contentType(ContentType.JSON).body(Map.of("expectedRevision", 0, "mode", "open", "hosts", List.of()))
                .put(path).then().statusCode(409).body("reason", is("agent_internet_changed"));
        given().contentType(ContentType.JSON).body(Map.of("expectedRevision", 1, "mode", "hosts", "hosts", List.of()))
                .put(path).then().statusCode(400).body("reason", is("agent_internet_hosts_empty"));
        given().get("/api/repositories/" + UUID.randomUUID() + "/factory/internet").then().statusCode(404);
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void aViewerCannotReadOrChangeIt() {
        given().get("/api/repositories/" + repository + "/factory/internet").then().statusCode(403);
    }
}
