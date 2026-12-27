package dev.codespire.orchestrator.llm;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.settings.AppSettingRepository;
import dev.codespire.orchestrator.settings.ReviewDiffLimit;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
class WorkerLlmCredentialsTest extends WorkerLlmFixture {

    @Inject ReviewDiffLimit diffLimit;
    @Inject AppSettingRepository settings;

    @Test
    void aRepositoryProviderUsesTheRepositoryModel() throws Exception {
        UUID named = provider("TEST-named", "openai", true);
        String reviewId = reviewOn(repository(named, namedModel));

        DefaultLlm llm = credentials.resolveForReview(reviewId, ROUND);

        assertTrue(llm.isSpendable(), "an enabled, priceable named choice is spendable: " + llm.detail());
        assertEquals(namedModel, llm.model(), "the review must spend the model its repository names");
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
}
