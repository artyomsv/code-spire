package dev.codespire.orchestrator.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.factory.HarnessCredentialPool;
import dev.codespire.orchestrator.factory.SeatSentences;
import dev.codespire.orchestrator.factory.TestPoolKeys;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.settings.AppSettingRepository;
import dev.codespire.orchestrator.settings.ReviewDiffLimit;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which LLM provider and model a review spends: the provider and model its repository names, else the default
 * provider with the default review model ({@code llm.default-model}). A named provider that cannot be spent refuses;
 * it never falls back, so the payer never changes without the operator choosing it.
 *
 * <p>The repository's choice is written with SQL rather than through its registry, so this suite tests the resolution
 * alone; the default provider and model are set together, as the dashboard sets them.
 */
@QuarkusTest
class WorkerLlmCredentialsTest {

    @Inject WorkerLlmCredentials credentials;
    @Inject LlmProviderRegistry providers;
    @Inject LlmDefaultModel defaultModels;
    @Inject LlmModelRegistry models;
    @Inject RepositoryRegistry repositories;
    @Inject ReviewProjection reviews;
    @Inject DataSource dataSource;
    @Inject ReviewDiffLimit diffLimit;
    @Inject AppSettingRepository settings;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;
    @Inject HarnessCredentialPool pool;
    @Inject ReviewKeyUse keyUse;

    /** The slot of a review's first round. */
    private static final String ROUND = "TEST-commit";

    private final List<UUID> createdProviders = new ArrayList<>();
    private final Map<String, UUID> keyIds = new HashMap<>();
    private String workspace;
    private String defaultModel;
    private String namedModel;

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

    @Test
    void aRepositoryProviderUsesTheRepositoryModel() throws Exception {
        UUID named = provider("TEST-named", "openai", true);
        String reviewId = reviewOn(repository(named, namedModel));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertTrue(llm.isSpendable(), "an enabled, priceable named choice is spendable: " + llm.detail());
        assertEquals(namedModel, llm.model(), "the review must spend the model its repository names");
    }

    /** The key that pays is one of the named provider's own, and the call goes to that provider's URL. */
    @Test
    void aReviewSpendsAKeyOfItsOwnProvider() throws Exception {
        UUID named = provider("TEST-named", "openai", true);
        TestPoolKeys.eraseOf(dataSource, named);
        TestPoolKeys.addTo(named, "TEST-own-" + UUID.randomUUID(), "TEST-own-key");

        DefaultLlm llm = credentials.resolveForReview(reviewOn(repository(named, namedModel)), ROUND);

        LlmCredential packed = mapper.readValue(
                encryption.decryptString(llm.packed(), LlmCredential.aad(workspace)), LlmCredential.class);
        assertEquals("TEST-own-key", packed.apiKey());
        assertEquals("https://llm.example.invalid", packed.baseUrl());
        assertEquals(keyUse.keyOf(ReviewIds.reviewId(new RepoRef(workspace, "TEST-repo"), 1), ROUND).orElseThrow(),
                llm.keyId(), "it names the key it carries");
        assertEquals(llm.keyId().toString(), packed.keyId(), "and tells the worker, which names it as the payer");
        assertEquals("TEST-named", llm.providerName());
    }

    /** Another provider's key never pays: the payer would change without the operator choosing it. */
    @Test
    void aProviderWithNoUsableKeyRefuses() throws Exception {
        UUID named = provider("TEST-keyless", "openai", true);
        TestPoolKeys.eraseOf(dataSource, named);
        String reviewId = reviewOn(repository(named, namedModel));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertEquals(DefaultLlm.Refusal.NO_USABLE_KEY, llm.refusal());
        assertTrue(llm.isKeyRefusal());
        assertTrue(llm.detail().startsWith("provider_key_unavailable"), llm.detail());
        assertTrue(llm.note().contains("TEST-keyless"), llm.note());
    }

    @Test
    void theDefaultProviderWithNoUsableKeyRefuses() throws Exception {
        TestPoolKeys.eraseOf(dataSource, createdProviders.getFirst());

        DefaultLlm llm = credentials.resolveForReview(reviewOn(repository(null, null)), ROUND);

        assertEquals(DefaultLlm.Refusal.NO_USABLE_KEY, llm.refusal());
        assertTrue(llm.note().contains("TEST-default-"), "the note names the default provider: " + llm.note());
    }

    /** The default provider has a key that can pay, and it does not: only a raised budget or the reset changes that. */
    @Test
    void aProviderWhoseKeysReachedTheirBudgetRefusesWithTheDate() throws Exception {
        UUID named = providerWithKeys("TEST-key-spent");
        String reviewId = reviewOn(repository(named, namedModel));
        assertEquals("TEST-key-spent", keyPackedFor(reviewId, ROUND));
        TestPoolKeys.spendBudget(dataSource, idOf("TEST-key-spent"));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        String until = SeatSentences.utc(TestPoolKeys.resetOf(named, idOf("TEST-key-spent")));
        assertEquals(DefaultLlm.Refusal.KEY_BUDGET_REACHED, llm.refusal());
        assertTrue(llm.isKeyRefusal());
        assertTrue(llm.detail().startsWith("key_budget_reached") && llm.detail().contains(until), llm.detail());
        assertTrue(llm.note().contains("TEST-rotating") && llm.note().contains(until), llm.note());
    }

    // ---- one key for each round -----------------------------------------------

    /** Two keys in rotation: without the round's record the second call would be paid with the other one. */
    @Test
    void everyCallOfARoundIsPaidWithOneKey() throws Exception {
        String reviewId = reviewOn(repository(providerWithKeys("TEST-key-a", "TEST-key-b"), namedModel));

        String first = keyPackedFor(reviewId, ROUND);

        assertEquals(first, keyPackedFor(reviewId, ROUND));
        assertEquals(first, keyPackedFor(reviewId, ROUND));
        assertEquals(idOf(first), keyUse.keyOf(reviewId, ROUND).orElseThrow(), "the record names the key that pays");
    }

    @Test
    void aNewRoundTakesTheNextKey() throws Exception {
        String reviewId = reviewOn(repository(providerWithKeys("TEST-key-a", "TEST-key-b"), namedModel));

        String first = keyPackedFor(reviewId, ROUND);
        String second = keyPackedFor(reviewId, ROUND + "#run2");

        assertNotEquals(first, second);
        assertEquals(first, keyPackedFor(reviewId, ROUND), "the first round keeps its own");
    }

    @Test
    void aRoundWhoseKeyWasRefusedGoesOnWithAnotherOne() throws Exception {
        String reviewId = reviewOn(repository(providerWithKeys("TEST-key-a", "TEST-key-b"), namedModel));
        String first = keyPackedFor(reviewId, ROUND);
        pool.markRejected(idOf(first));

        String second = keyPackedFor(reviewId, ROUND);

        assertNotEquals(first, second);
        assertEquals(idOf(second), keyUse.keyOf(reviewId, ROUND).orElseThrow(), "the round's later charges name it");
        assertEquals(second, keyPackedFor(reviewId, ROUND));
    }

    @Test
    void aRoundWhoseOnlyKeyWasRefusedIsRefused() throws Exception {
        String reviewId = reviewOn(repository(providerWithKeys("TEST-key-only"), namedModel));
        pool.markRejected(idOf(keyPackedFor(reviewId, ROUND)));

        assertEquals(DefaultLlm.Refusal.NO_USABLE_KEY, credentials.resolveForReview(reviewId, ROUND).refusal());
    }

    /** The recorded key still works, but it is the old provider's: at the new provider's URL it would be given away. */
    @Test
    void aRoundMovedToAnotherProviderLeavesTheOldProvidersKeyBehind() throws Exception {
        UUID repository = repository(providerWithKeys("TEST-key-old"), namedModel);
        String reviewId = reviewOn(repository);
        assertEquals("TEST-key-old", keyPackedFor(reviewId, ROUND));
        execute("UPDATE repository SET review_llm_provider_id=? WHERE id=?", providerWithKeys("TEST-key-new"), repository);

        assertEquals("TEST-key-new", keyPackedFor(reviewId, ROUND));
        assertEquals(idOf("TEST-key-new"), keyUse.keyOf(reviewId, ROUND).orElseThrow());
    }

    /** Priceability comes first: a pick for a call that is then refused would take another review's turn. */
    @Test
    void anUnpriceableModelTakesNoPlaceInTheRotation() throws Exception {
        UUID named = providerWithKeys("TEST-key-unspent");
        String reviewId = reviewOn(repository(named, "TEST-uncatalogued-" + UUID.randomUUID()));

        assertEquals(DefaultLlm.Refusal.MODEL_NOT_PRICEABLE, credentials.resolveForReview(reviewId, ROUND).refusal());

        assertEquals(0L, count("SELECT count(*) FROM harness_credential WHERE provider_id=?"
                + " AND last_used_at IS NOT NULL", named));
        assertEquals(Optional.empty(), keyUse.keyOf(reviewId, ROUND));
    }

    private String keyPackedFor(String reviewId, String slot) throws Exception {
        DefaultLlm llm = credentials.resolveForReview(reviewId, slot);
        assertTrue(llm.isSpendable(), llm.detail());
        return mapper.readValue(encryption.decryptString(llm.packed(), LlmCredential.aad(workspace)), LlmCredential.class)
                .apiKey();
    }

    @Test
    void theDefaultProviderUsesTheDefaultModel() throws Exception {
        String reviewId = reviewOn(repository(null, null));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertTrue(llm.isSpendable(), llm.detail());
        assertEquals(defaultModel, llm.model(), "a repository naming no provider spends the default review model");
    }

    /** A legacy review row has no repository (V60 left it null), and some reviews have no row yet. */
    @Test
    void aReviewWithoutARepositoryUsesTheGlobalDefault() throws Exception {
        RepoRef repo = new RepoRef(workspace, "TEST-repo");
        String legacy = ReviewIds.reviewId(repo, 7);
        execute("INSERT INTO review_status(review_id,workspace,slug,pr_id,status) VALUES (?,?,?,?,'received')",
                legacy, repo.workspace(), repo.slug(), 7L);

        assertEquals(defaultModel, credentials.resolveForReview(legacy, ROUND).model(),
                "a review row without a repository keeps the global default");
        assertEquals(defaultModel, credentials.resolveForReview(ReviewIds.reviewId(repo, 8), ROUND).model(),
                "a review with no row at all keeps the global default");
    }

    @Test
    void noDefaultModelIsRefusedNoDefaultModel() throws Exception {
        execute("DELETE FROM app_setting WHERE key=?", LlmDefaultModel.KEY);
        String reviewId = reviewOn(repository(null, null));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertEquals(DefaultLlm.Refusal.NO_DEFAULT_MODEL, llm.refusal(),
                "a default provider without a default model must refuse, not spend some other model");
        assertEquals("No default review model is selected. Choose one in Settings → AI providers → Models.",
                llm.note());
    }

    @Test
    void aSwitchedOffNamedProviderRefusesRatherThanFallingBack() throws Exception {
        UUID named = provider("TEST-switched-off", "openai", false);
        String reviewId = reviewOn(repository(named, namedModel));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertEquals(DefaultLlm.Refusal.REPOSITORY_PROVIDER_OFF, llm.refusal(),
                "a switched-off named provider must refuse, never fall back to the default");
        assertTrue(llm.note().contains("TEST-switched-off"), "the note names the provider: " + llm.note());
    }

    /** The priceability guard applies to a repository's model exactly as to the default. */
    @Test
    void anUnpriceableModelIsStillRefused() throws Exception {
        UUID named = provider("TEST-unpriceable", "openai", true);
        String rateless = "TEST-uncatalogued-" + UUID.randomUUID().toString().substring(0, 8);
        String reviewId = reviewOn(repository(named, rateless));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertEquals(DefaultLlm.Refusal.MODEL_NOT_PRICEABLE, llm.refusal());
        assertEquals(rateless, llm.model(), "the refusal names the repository's model, not the default's");
    }

    /** A gateway setup: an anthropic-type provider in front of an openai model runs, as it did before the split. */
    @Test
    void aVendorMismatchStillRuns() throws Exception {
        UUID named = provider("TEST-gateway", "anthropic", true);
        String reviewId = reviewOn(repository(named, namedModel));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertTrue(llm.isSpendable(), "a vendor mismatch is a warning, not a refusal: " + llm.detail());
        assertEquals(namedModel, llm.model());
    }

    /** A switched-off model keeps running for API reviews (pricing ignores enabled); attention asks for another. */
    @Test
    void aSwitchedOffChosenModelStillRuns() throws Exception {
        String off = catalogued("TEST-off-model-" + UUID.randomUUID().toString().substring(0, 8), false);
        UUID named = provider("TEST-named-off-model", "openai", true);
        String reviewId = reviewOn(repository(named, off));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertTrue(llm.isSpendable(), "a switched-off chosen model still runs: " + llm.detail());
        assertEquals(off, llm.model());
    }

    /**
     * Review input limit: the Review diff limit rides the packed credential, and a manual model, which has no window
     * in the catalog, packs none (the worker keeps today's budgets).
     */
    @Test
    void theReviewDiffLimitRidesTheCredential() throws Exception {
        diffLimit.set(90_000);
        try {
            DefaultLlm llm = credentials.resolveForReview(reviewOn(repository(null, null)), ROUND);

            LlmCredential packed = mapper.readValue(
                    encryption.decryptString(llm.packed(), LlmCredential.aad(workspace)), LlmCredential.class);
            assertEquals(90_000, packed.diffTokenCap());
            assertNull(packed.maxInputTokens(), "a manual model has no context window");
        } finally {
            diffLimit.set(null);
        }
    }

    /**
     * PR 456, code-quality/M-5: an invalid stored limit packs the lowest limit, never none and never a refusal: a
     * 24,000-token diff cap. With a known window a RECONCILE may then get up to 24,000, more than its old 12,000
     * (DiffBudgetTest: theSettingNeverLowersTheBudgetUnderTheDefault,
     * theSettingAtTheReviewMinimumLeavesAReconcileAtItsOwnDefaultOrMore).
     */
    @Test
    void anInvalidStoredLimitPacksTheLowestLimit() throws Exception {
        settings.set(ReviewDiffLimit.KEY, "TEST-abc");
        try {
            DefaultLlm llm = credentials.resolveForReview(reviewOn(repository(null, null)), ROUND);

            assertTrue(llm.isSpendable(), "an invalid limit never blocks a review");
            LlmCredential packed = mapper.readValue(
                    encryption.decryptString(llm.packed(), LlmCredential.aad(workspace)), LlmCredential.class);
            assertEquals(ReviewDiffLimit.MIN_TOKENS, packed.diffTokenCap());
        } finally {
            diffLimit.set(null);
        }
    }

    // ---- fixture -------------------------------------------------------------

    /** An enabled provider whose only keys have these secrets. */
    private UUID providerWithKeys(String... secrets) throws Exception {
        UUID id = provider("TEST-rotating", "openai", true);
        TestPoolKeys.eraseOf(dataSource, id);
        for (String secret : secrets) {
            keyIds.put(secret, TestPoolKeys.addTo(id, "TEST-round-" + UUID.randomUUID(), secret));
        }
        return id;
    }

    private UUID idOf(String secret) {
        return keyIds.get(secret);
    }

    private long count(String sql, Object parameter) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, parameter);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private String catalogued(String name, boolean enabled) {
        models.create(new LlmModelInput("openai", name, name, "UNMETERED", Map.of(),
                null, null, null, null, enabled, List.of()));
        return name;
    }

    private UUID provider(String name, String type, boolean enabled) {
        UUID id = UUID.fromString(providers.create(new LlmProviderInput(name, type,
                "https://llm.example.invalid", "TEST-key", null, null, enabled, false, null)).id());
        createdProviders.add(id);
        return id;
    }

    private UUID repository(UUID reviewProvider, String reviewModel) throws Exception {
        UUID id = repositories.create(new RepositoryInput("github", "https://github.example.invalid",
                workspace, "TEST-repo", true, null, null)).id();
        if (reviewProvider != null) {
            execute("UPDATE repository SET review_llm_provider_id=?, review_llm_model=? WHERE id=?",
                    reviewProvider, reviewModel, id);
        }
        return id;
    }

    private String reviewOn(UUID repository) {
        RepoRef repo = new RepoRef(workspace, "TEST-repo");
        String reviewId = ReviewIds.reviewId(repo, 1);
        assertTrue(reviews.claimRepository(reviewId, repository, repo, 1), "the review row names the repository");
        return reviewId;
    }

    private void execute(String sql, Object... parameters) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) ps.setObject(i + 1, parameters[i]);
            ps.executeUpdate();
        }
    }
}
