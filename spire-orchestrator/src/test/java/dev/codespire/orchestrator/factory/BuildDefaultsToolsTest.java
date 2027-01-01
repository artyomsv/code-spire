package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.ToolImages;
import dev.codespire.orchestrator.llm.LlmModelInput;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.provider.ProviderRegistry;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The tools of each check in a build setup: what a save keeps and what it refuses. */
@QuarkusTest
@TestSecurity(user = "TEST-build-admin", roles = "spire-admin")
class BuildDefaultsToolsTest {

    private static final List<List<String>> JDK_FOR_THE_FIRST = List.of(List.of("jdk21"), List.of());

    @Inject BuildDefaults defaults;
    @Inject RepositoryRegistry repositories;
    @Inject ProviderRegistry providers;
    @Inject LlmModelRegistry models;
    @Inject DataSource dataSource;

    UUID repository;
    String model;

    @BeforeEach
    void setup() {
        TestCheckTools.install();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        UUID account = UUID.fromString(providers.create(new ProviderInput("TEST-tools-" + suffix, "github",
                "https://github.example.invalid", "bearer", null, "TEST-token", "TEST-bot", true,
                List.of(), "TEST-bot", null, "REVIEWER")).id());
        repository = repositories.create(new RepositoryInput("github", "https://github.example.invalid",
                "TEST-tools", "TEST-repo-" + suffix, true, account, null)).id();
        model = "TEST-model-" + suffix;
        models.create(new LlmModelInput("openai", model, "TEST model", "METERED",
                Map.of("INPUT", 100L, "OUTPUT", 200L), "max_tokens", true, null, Map.of(), true,
                List.of("CACHED_INPUT", "CACHE_WRITE", "REASONING")));
    }

    private BuildDefaults.Input input(List<String> commands, List<List<String>> tools) {
        return new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null, commands, null,
                null, null, tools);
    }

    private BuildDefaults.Defaults save(List<String> commands, List<List<String>> tools) {
        return defaults.save(repository, input(commands, tools), "TEST-operator");
    }

    private String refusal(List<String> commands, List<List<String>> tools) {
        return assertThrows(BuildDefaults.Refused.class, () -> save(commands, tools)).reason();
    }

    private static void workersSay(Set<ToolImages> atWork, boolean isRegistryUsable) {
        QuarkusMock.installMockForType(TestCheckTools.with(atWork, isRegistryUsable), CheckTools.class);
    }

    @Test
    void aBlankCommandTakesItsToolsWithIt() {
        BuildDefaults.Defaults saved = save(List.of("a", " ", "b"), List.of(List.of("jdk21"), List.of("jdk25"), List.of("node22")));

        assertEquals(List.of("a", "b"), saved.verifyCommands());
        assertEquals(List.of(List.of("jdk21"), List.of("node22")), saved.verifyTools());
        assertEquals(saved, defaults.get(repository));
    }

    /** JSON can hold null in both lists. */
    @Test
    void aNullCommandIsABlankOneAndANullListIsNoTools() {
        BuildDefaults.Defaults saved = save(Arrays.asList("a", null, "b"), Arrays.asList(null, List.of("jdk25"), List.of("jdk21")));

        assertEquals(List.of("a", "b"), saved.verifyCommands());
        assertEquals(List.of(List.of(), List.of("jdk21")), saved.verifyTools());
    }

    @Test
    void aListOfAnotherLengthIsRefused() {
        assertEquals("verify_tools_mismatch", refusal(List.of("a", "b"), List.of(List.of("jdk21"))));
        assertEquals("verify_tools_mismatch", refusal(List.of("a", " "), List.of(List.of("jdk21"))), "the typed lines are counted");
    }

    @Test
    void aBadChoiceIsRefusedWithItsCheck() {
        assertEquals("verify_tools:2:tool_needs:TEST Maven 3.9:JDK", refusal(List.of("a", "b"), List.of(List.of(), List.of("maven39"))));
        assertEquals("verify_tools:1:tool_unknown:no-such-tool", refusal(List.of("a"), List.of(List.of("no-such-tool"))));
    }

    /** The reason is shown and logged, so it must not carry any text that a caller sends. */
    @Test
    void aTextThatIsNoToolIdIsNotRepeated() {
        assertEquals("verify_tools_invalid", refusal(List.of("a"), List.of(List.of("TEST secret\ntext"))));
        assertEquals("verify_tools_invalid", refusal(List.of("a"), List.of(Arrays.asList((String) null))));
    }

    @Test
    void aCallerThatSendsNoToolsKeepsThemWhileTheCommandsAreUnchanged() {
        save(List.of("a", "b"), JDK_FOR_THE_FIRST);

        assertEquals(JDK_FOR_THE_FIRST, save(List.of("a", " ", "b"), null).verifyTools());
        assertEquals("verify_tools_required", refusal(List.of("b", "a"), null));
        assertEquals("verify_tools_required", refusal(List.of(), null));

        save(List.of("a", "b"), List.of(List.of(), List.of()));
        assertEquals(List.of(List.of()), save(List.of("c"), null).verifyTools(), "nothing is lost when no check has tools");
    }

    @Test
    void toolsWithoutARegistryAreRefusedWhenAWorkerNeedsOne() {
        workersSay(Set.of(ToolImages.REGISTRY_REQUIRED), false);
        assertEquals("image_registry_required", refusal(List.of("a", "b"), JDK_FOR_THE_FIRST));
        assertEquals(List.of(List.of()), save(List.of("a"), List.of(List.of())).verifyTools(), "the agent image needs no registry");

        workersSay(Set.of(ToolImages.REGISTRY_REQUIRED), true);
        assertEquals(JDK_FOR_THE_FIRST, save(List.of("a", "b"), JDK_FOR_THE_FIRST).verifyTools());
    }

    @Test
    void toolsAreSavedWhenNoWorkerIsUp() {
        workersSay(Set.of(), false);

        assertEquals(JDK_FOR_THE_FIRST, save(List.of("a", "b"), JDK_FOR_THE_FIRST).verifyTools());
    }

    /** What a row from before the tools has, and what such a setup still gets. */
    @Test
    void aSetupWithoutToolsIsStoredAsBefore() throws SQLException {
        save(List.of("a", "b"), List.of(List.of(), List.of()));

        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT verify_tools::text FROM repository_build_defaults WHERE repository_id=?")) {
            ps.setObject(1, repository);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals("[]", rs.getString(1));
            }
        }
        assertEquals(List.of(List.of(), List.of()), defaults.get(repository).verifyTools());
    }

    /** An older orchestrator writes the commands alone. */
    @Test
    void theTableRefusesToolsForAnotherNumberOfCommands() {
        save(List.of("a", "b"), JDK_FOR_THE_FIRST);

        assertThrows(SQLException.class, () -> {
            try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                    "UPDATE repository_build_defaults SET verify_commands='{a}' WHERE repository_id=?")) {
                ps.setObject(1, repository);
                ps.executeUpdate();
            }
        });
    }

    @Test
    void theApiKeepsTheToolsAndOffersThem() {
        String build = "/api/repositories/" + repository + "/factory/build";
        given().contentType(ContentType.JSON)
                .body(Map.of("expectedRevision", 0, "baseBranch", "main", "harness", "codex", "model", model,
                        "verifyCommands", List.of("a", "b"), "verifyTools", JDK_FOR_THE_FIRST))
                .put(build).then().statusCode(200).body("verifyTools", is(JDK_FOR_THE_FIRST))
                .body("toolNames", is(Map.of("jdk21", "TEST JDK 21")));
        given().get(build).then().statusCode(200).body("revision", is(1)).body("baseBranch", is("main"))
                .body("verifyTools", is(JDK_FOR_THE_FIRST)).body("toolNames", is(Map.of("jdk21", "TEST JDK 21")));

        given().get(build + "/options").then().statusCode(200)
                .body("checkImages", is("READY"))
                .body("tools.id", is(List.of("jdk21", "jdk25", "maven39", "node22")))
                .body("tools[2].name", is("TEST Maven 3.9")).body("tools[2].label", is("TEST Maven 3.9.0"))
                .body("tools[2].needs", is(List.of("JDK")))
                .body(not(containsString("registry.invalid")));
    }
}
