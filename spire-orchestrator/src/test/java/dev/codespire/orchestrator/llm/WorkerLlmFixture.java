package dev.codespire.orchestrator.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.factory.TestPoolKeys;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A default provider with its model, and a repository that can name another, for the tests of
 * {@link WorkerLlmCredentials}.
 */
abstract class WorkerLlmFixture {

    @Inject WorkerLlmCredentials credentials;
    @Inject LlmProviderRegistry providers;
    @Inject LlmDefaultModel defaultModels;
    @Inject LlmModelRegistry models;
    @Inject RepositoryRegistry repositories;
    @Inject ReviewProjection reviews;
    @Inject DataSource dataSource;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;

    /** The slot of a review's first round. */
    static final String ROUND = "TEST-commit";

    final List<UUID> createdProviders = new ArrayList<>();
    String workspace;
    String defaultModel;
    String namedModel;

    @BeforeEach
    void defaultProvider() throws Exception {
        execute("DELETE FROM app_setting WHERE key=?", LlmDefaultModel.KEY);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        workspace = "TEST-llm-" + suffix;
        defaultModel = catalogued("TEST-default-model-" + suffix, true);
        namedModel = catalogued("TEST-named-model-" + suffix, true);
        UUID defaultId = provider("TEST-default-" + suffix, "openai", true);
        defaultModels.setDefaultProvider(defaultId, defaultModel);
    }

    /**
     * The repository row and the review row go first, because the repository names a provider and a
     * provider a repository names cannot be deleted; then this suite's providers and the default model, so the next
     * suite's reset finds nothing of ours.
     */
    @AfterEach
    void removeFixture() throws Exception {
        TestPoolKeys.forgetSpending(dataSource);
        execute("DELETE FROM review_status WHERE workspace=?", workspace);
        execute("DELETE FROM review_key_use WHERE review_id LIKE ?", "review::" + workspace + "/%");
        execute("DELETE FROM repository_registration_bridge WHERE target=?", workspace + "/TEST-repo");
        execute("DELETE FROM repository_account WHERE repository_id IN (SELECT id FROM repository WHERE workspace=?)", workspace);
        execute("DELETE FROM repository WHERE workspace=?", workspace);
        for (UUID id : createdProviders) {
            TestPoolKeys.eraseOf(dataSource, id);
            execute("DELETE FROM llm_provider WHERE id=?", id);
        }
        execute("DELETE FROM app_setting WHERE key=?", LlmDefaultModel.KEY);
    }

    String catalogued(String name, boolean enabled) {
        models.create(new LlmModelInput("openai", name, name, "UNMETERED", Map.of(),
                null, null, null, null, enabled, List.of()));
        return name;
    }

    UUID provider(String name, String type, boolean enabled) {
        UUID id = UUID.fromString(providers.create(new LlmProviderInput(name, type,
                "https://llm.example.invalid", "TEST-key", null, null, enabled, false, null)).id());
        createdProviders.add(id);
        return id;
    }

    UUID repository(UUID reviewProvider, String reviewModel) throws Exception {
        UUID id = repositories.create(new RepositoryInput("github", "https://github.example.invalid",
                workspace, "TEST-repo", true, null, null)).id();
        if (reviewProvider != null) {
            execute("UPDATE repository SET review_llm_provider_id=?, review_llm_model=? WHERE id=?",
                    reviewProvider, reviewModel, id);
        }
        return id;
    }

    String reviewOn(UUID repository) {
        RepoRef repo = new RepoRef(workspace, "TEST-repo");
        String reviewId = ReviewIds.reviewId(repo, 1);
        assertTrue(reviews.claimRepository(reviewId, repository, repo, 1), "the review row names the repository");
        return reviewId;
    }

    void execute(String sql, Object... parameters) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) ps.setObject(i + 1, parameters[i]);
            ps.executeUpdate();
        }
    }
}
