package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.HarnessImageResult;
import dev.codespire.orchestrator.llm.LlmModelInput;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.provider.ProviderRegistry;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The agent image of a build setup: chosen by a listed name, kept, and checked against what ITS image runs (artyomsv/code-spire#634). */
@QuarkusTest
@TestSecurity(user = "TEST-build-admin", roles = "spire-admin")
class BuildDefaultsToolchainTest {

    private static final String JAVA_IMAGE = "TEST-java-image";

    @Inject BuildDefaults defaults;
    @Inject RepositoryRegistry repositories;
    @Inject ProviderRegistry providers;
    @Inject LlmModelRegistry models;
    @Inject HarnessCatalogues catalogues;
    @Inject FactoryConfig config;
    @Inject DataSource dataSource;

    UUID repository;
    String model;

    @BeforeEach
    void setup() throws SQLException {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        UUID account = UUID.fromString(providers.create(new ProviderInput("TEST-toolchain-" + suffix, "github",
                "https://github.example.invalid", "bearer", null, "TEST-token", "TEST-bot", true,
                List.of(), "TEST-bot", null, "REVIEWER")).id());
        repository = repositories.create(new RepositoryInput("github", "https://github.example.invalid",
                "TEST-toolchain", "TEST-repo-" + suffix, true, account, null)).id();
        model = "TEST-model-" + suffix;
        models.create(new LlmModelInput("openai", model, "TEST model", "METERED",
                Map.of("INPUT", 100L, "OUTPUT", 200L), "max_tokens", true, null, Map.of(), true,
                List.of("CACHED_INPUT", "CACHE_WRITE", "REASONING")));
        forgetTheCatalogue();
    }

    @AfterEach
    void forgetTheCatalogue() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("DELETE FROM harness_catalogue");
        }
    }

    /** A build that must compile names an image the operator listed; a free reference is no name and is refused. */
    @Test
    void aSetupChoosesAListedAgentImageByName() {
        assertEquals("toolchain_unconfigured", refusal(inImage(0, "test-gone")));
        assertEquals("toolchain_unconfigured", refusal(inImage(0, "TEST-registry/any-image:1")));

        assertEquals("test-java", defaults.save(repository, inImage(0, "test-java"), "TEST-operator").toolchain());
        assertEquals(new HarnessImage("codex", "test-java"), defaults.get(repository).image());
        assertNull(defaults.save(repository, inImage(1, ""), "TEST-operator").toolchain(), "blank is the harness's own image");
    }

    /** A dashboard tab from before the choice, or a client that does not know it, must not drop the image unseen. */
    @Test
    void aSaveThatDoesNotKnowTheAgentImageKeepsIt() {
        defaults.save(repository, inImage(0, "test-java"), "TEST-operator");

        given().contentType(ContentType.JSON)
                .body(Map.of("expectedRevision", 1, "baseBranch", "develop", "harness", "codex", "model", model))
                .put("/api/repositories/" + repository + "/factory/build").then().statusCode(200)
                .body("baseBranch", is("develop"), "toolchain", is("test-java"));
    }

    /** The kept name is checked like a typed one: one the deployment took off the list cannot run a build. */
    @Test
    void aKeptAgentImageThatIsNoLongerListedIsRefused() throws SQLException {
        defaults.save(repository, inImage(0, "test-java"), "TEST-operator");
        storedOn("codex", "test-gone");

        assertEquals("toolchain_unconfigured", refusal(inImage(1, null)));
    }

    /** A name belongs to one harness, so a save that changes the harness and names no image takes that harness's own. */
    @Test
    void anAgentImageIsNotKeptForAnotherHarness() throws SQLException {
        defaults.save(repository, inImage(0, "test-java"), "TEST-operator");
        storedOn("test_other", "test-java");

        assertNull(defaults.save(repository, inImage(1, null), "TEST-operator").toolchain());
    }

    private void storedOn(String harness, String toolchain) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE repository_build_defaults SET harness=?, toolchain=? WHERE repository_id=?")) {
            ps.setString(1, harness); ps.setString(2, toolchain); ps.setObject(3, repository);
            assertEquals(1, ps.executeUpdate());
        }
    }

    @Test
    void theOptionsOfferTheNamesAndNeverTheImages() {
        String options = given().get("/api/repositories/" + repository + "/factory/build/options").then().statusCode(200)
                .body("toolchains.codex", is(List.of("test-java"))).extract().asString();

        assertFalse(options.contains("TEST-java-image"), options);
    }

    /**
     * A specification and a plan run in the harness's own image. A setup whose model only the Java image runs would save,
     * and then no ticket of the repository could be drafted.
     */
    @Test
    void aGeneratedSetupNeedsAModelThatBothImagesRun() {
        runs(config.agentImage().get("codex"), "TEST-other-model");
        runs(JAVA_IMAGE, model, "high");

        assertEquals("model_not_run_by_harness", refusal(preparing(0, BuildDefaults.GENERATED, null)));
        assertEquals("test-java", defaults.save(repository, preparing(0, BuildDefaults.COMPOSED, null), "TEST-operator").toolchain(),
                "a copied ticket has no draft run");
    }

    /** The thinking level goes to both runs too. */
    @Test
    void aGeneratedSetupNeedsALevelThatBothImagesOffer() {
        runs(config.agentImage().get("codex"), model, "low");
        runs(JAVA_IMAGE, model, "low", "high");

        assertEquals("effort_not_offered", refusal(preparing(0, BuildDefaults.GENERATED, "high")));
        assertEquals("low", defaults.save(repository, preparing(0, BuildDefaults.GENERATED, "low"), "TEST-operator").effort());
    }

    /** A form that does not send the preparation keeps the stored one, so that is the one the check must read. */
    @Test
    void aKeptGeneratedPreparationIsCheckedLikeATypedOne() {
        defaults.save(repository, preparing(0, BuildDefaults.GENERATED, null), "TEST-operator");
        runs(config.agentImage().get("codex"), "TEST-other-model");
        runs(JAVA_IMAGE, model, "high");

        assertEquals("model_not_run_by_harness", refusal(preparing(1, null, null)));
    }

    /** The form can offer only what it is told, so each listed image comes with its own models. */
    @Test
    void theOptionsNameTheModelsOfEachImage() {
        runs(config.agentImage().get("codex"), "TEST-other-model");
        runs(JAVA_IMAGE, model, "high");

        given().get("/api/repositories/" + repository + "/factory/build/options").then().statusCode(200)
                .body("models.codex.offered.slug", is(List.of()))
                .body("toolchainModels.codex.'test-java'.status", is("OK"))
                .body("toolchainModels.codex.'test-java'.offered.slug", is(List.of(model)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void optionsKeepObservationAndFailureTimesSeparateForEachImage(boolean toolchain) {
        String own = config.agentImage().get("codex");
        String image = toolchain ? JAVA_IMAGE : own;
        HarnessImage key = new HarnessImage("codex", toolchain ? "test-java" : null);
        String harnessPath = "models.codex";
        String javaPath = "toolchainModels.codex.'test-java'";
        String path = toolchain ? javaPath : harnessPath;
        String other = toolchain ? harnessPath : javaPath;
        runs(toolchain ? own : JAVA_IMAGE, model, "medium");

        Map<String, Object> healthy = options()
                .body(path + ".status", is("UNKNOWN"))
                .body(path + ".observedAt", nullValue())
                .body(path + ".failedAt", nullValue())
                .body(other + ".status", is("OK"))
                .extract().jsonPath().getMap(other);

        Instant request = Instant.parse("2027-01-01T00:00:00Z");
        unavailable(image, request);
        Instant firstFailure = catalogues.get(key).orElseThrow().failedAt();
        options().body(path + ".status", is("IMAGE_UNAVAILABLE"))
                .body(path + ".observedAt", nullValue())
                .body(path + ".failedAt", is(firstFailure.toString()))
                .body(other, is(healthy));

        observed(image, request.plusSeconds(1), "low");
        Instant original = catalogues.get(key).orElseThrow().observedAt();
        offered(path, original, "low").body(path + ".failedAt", nullValue());
        unavailable(image, request.plusSeconds(2));
        Instant latestFailure = catalogues.get(key).orElseThrow().failedAt();
        assertTrue(latestFailure.isAfter(original));
        String response = offered(path, original, "low")
                .body(path + ".failedAt", is(latestFailure.toString()))
                .body(other, is(healthy)).extract().asString();
        assertFalse(response.contains(image), response);
        assertFalse(response.contains("TEST-private-pin"), response);

        observed(image, request.plusSeconds(3), "high");
        Instant recovered = catalogues.get(key).orElseThrow().observedAt();
        assertTrue(recovered.isAfter(latestFailure));
        offered(path, recovered, "high")
                .body(path + ".failedAt", nullValue())
                .body(other, is(healthy));
    }

    private ValidatableResponse options() {
        return given().get("/api/repositories/" + repository + "/factory/build/options").then().statusCode(200);
    }

    private ValidatableResponse offered(String path, Instant observation, String level) {
        return options().body(path + ".status", is("OK"))
                .body(path + ".offered.slug", is(List.of(model)))
                .body(path + ".offered[0].efforts", is(List.of(level)))
                .body(path + ".keyPriced", is(List.of(model)))
                .body(path + ".observedAt", is(observation.toString()));
    }

    private void unavailable(String image, Instant request) {
        catalogues.record(new HarnessImageResult.Described("TEST-request", "codex", image,
                HarnessImageResult.Status.IMAGE_UNAVAILABLE, List.of(), null, request));
    }

    private void observed(String image, Instant request, String level) {
        catalogues.record(new HarnessImageResult.Described("TEST-request", "codex", image, HarnessImageResult.Status.OK,
                List.of(new HarnessImageResult.Model(model, model, level, List.of(level), true, 1)),
                "TEST-private-pin", request));
    }

    /** What the run worker reports that an image runs. */
    private void runs(String image, String slug, String... levels) {
        catalogues.record(new HarnessImageResult.Described("TEST-request", "codex", image, HarnessImageResult.Status.OK,
                List.of(new HarnessImageResult.Model(slug, slug, "medium", Stream.of(levels).toList(), true, 1)), null, Instant.now()));
    }

    private String refusal(BuildDefaults.Input input) {
        return assertThrows(BuildDefaults.Refused.class, () -> defaults.save(repository, input, "TEST-operator")).reason();
    }

    private BuildDefaults.Input inImage(long revision, String toolchain) {
        return new BuildDefaults.Input(revision, "main", "codex", model, null, null, List.of(), null, null, toolchain);
    }

    private BuildDefaults.Input preparing(long revision, String preparation, String effort) {
        return new BuildDefaults.Input(revision, "main", "codex", model, effort, null, List.of(), null, preparation, "test-java");
    }
}
