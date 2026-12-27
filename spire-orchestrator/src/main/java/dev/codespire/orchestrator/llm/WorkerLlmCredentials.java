package dev.codespire.orchestrator.llm;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.contract.llm.ModelParamProfile;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.HarnessCredentialPool;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.PoolMember;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.repository.RepositoryRegistry.ReviewLlmChoice;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Optional;
import java.util.UUID;

/**
 * Resolves the LLM provider of a review and packs its config with one of its keys, encrypted, onto a paid command
 * (ADR-018) — the LLM analog of {@link dev.codespire.orchestrator.provider.WorkerCredentials} for SCM.
 */
@ApplicationScoped
public class WorkerLlmCredentials {

    private static final Logger LOG = Logger.getLogger(WorkerLlmCredentials.class);

    /** How often a round's key is chosen again when each choice stops paying at once. One repeat is already rare. */
    private static final int KEY_TRIES = 5;

    @Inject
    LlmProviderRegistry registry;

    @Inject
    LlmModelRegistry models;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    @Inject
    ReviewProjection reviews;

    @Inject
    RepositoryRegistry repositories;

    @Inject
    ReviewInputLimits inputLimits;

    @Inject
    HarnessCredentialPool pool;

    @Inject
    ReviewKeyUse keyUse;

    /** The review round or the reply a call belongs to; all its calls are paid with one key ({@link ReviewKeyUse}). */
    record Round(String reviewId, String slot) {

        String workspace() {
            return ReviewIds.parse(reviewId).repo().workspace();
        }
    }

    /** What a call spends: where it goes, the key that pays, and the model. The key masks itself in a log line. */
    private record Spend(LlmProviderConfig provider, PoolMember key, String model) {
    }

    /**
     * The encrypted default LLM credential bound to the review's workspace, or the reason it must not be spent.
     *
     * <p>The priceability check lives HERE rather than at each emit site, because pricing happens only
     * when the result comes back: this is the last point at which an unpriceable call can be prevented
     * rather than merely reported, and a caller cannot take the credential without being told. The
     * review path checked; the conversation path did not, so an upgraded deployment refused new reviews
     * while an author replying in a live thread still made the bot spend.
     *
     * <p>The model is the default review model ({@link LlmDefaultModel}), not a field of the provider. Both are read
     * in one statement, so a default changed meanwhile is seen whole or not at all, never one provider with the other
     * default's model; a database fault throws, so a hiccup is redelivered rather than refused {@code NO_DEFAULT_MODEL}.
     * A model of another vendor than the provider still runs (a gateway setup); attention warns about it.
     *
     * <p>An unpriceable model is refused BEFORE packing, so no credential is encrypted for a call that
     * will not be made.
     */
    DefaultLlm resolveDefault(Round round) {
        Optional<LlmProviderRegistry.ResolvedDefault> found = registry.resolveDefaultWithModel();
        if (found.isEmpty()) {
            return DefaultLlm.noDefaultProvider();
        }
        LlmProviderRegistry.ResolvedDefault pair = found.orElseThrow();
        if (pair.model() == null) {
            return DefaultLlm.noDefaultModel();
        }
        return priced(pair.provider(), pair.model(), round);
    }

    /**
     * The encrypted LLM credential a review and its replies spend, or the reason it must not be spent:
     * the provider the review's repository names, else the global default.
     *
     * <p>A review with no repository (a legacy row, or no row yet) and a repository that names none keep
     * the default. A named provider is never replaced by the default: switched off, it refuses, so the
     * payer does not change without the operator choosing it. The priceability guard applies to it
     * exactly as to the default.
     *
     * @param keySlot the round's slot ({@link CallRefs#reviewSlot}), which every call of the round passes, a separate
     *                agent's too, or the reply's ({@link CallRefs#followUpSlot})
     */
    public DefaultLlm resolveForReview(String reviewId, String keySlot) {
        Round round = new Round(reviewId, keySlot);
        Optional<ReviewLlmChoice> named = reviews.repositoryIdOf(reviewId).flatMap(repositories::reviewLlmChoice);
        if (named.isEmpty()) {
            return resolveDefault(round);
        }
        // A provider a repository names cannot be deleted, so an empty answer is a row removed under us;
        // it refuses like a switched-off one rather than falling back.
        ReviewLlmChoice choice = named.orElseThrow();
        Optional<LlmProviderConfig> found = registry.resolveById(choice.providerId());
        if (found.isEmpty()) {
            return DefaultLlm.repositoryProviderOff(choice.providerId().toString());
        }
        LlmProviderConfig cfg = found.orElseThrow();
        if (!cfg.enabled()) {
            return DefaultLlm.repositoryProviderOff(cfg.name());
        }
        // V119's CHECK keeps the model beside the provider; a null here is refused as unpriceable, never packed.
        return priced(cfg, choice.model() == null ? "" : choice.model(), round);
    }

    /**
     * An unpriceable model is refused BEFORE a key is picked, because a pick takes a place in the rotation. A
     * switched-off or retired model still runs, as API reviews always have ({@code isPriceable} ignores
     * {@code enabled}); attention asks the operator to choose another.
     *
     * <p>The key is one of the provider's own. A provider with none usable refuses; the log says what state its keys
     * are in.
     */
    private DefaultLlm priced(LlmProviderConfig cfg, String model, Round round) {
        if (!models.isPriceable(model)) {
            return DefaultLlm.notPriceable(model);
        }
        Selection selection = keyFor(round, cfg.id());
        if (selection instanceof Selection.Chosen chosen) {
            return DefaultLlm.spendable(pack(new Spend(cfg, chosen.member(), model), round.workspace()), model)
                    .paidBy(cfg.name(), chosen.member().id());
        }
        LOG.warnf("LLM provider '%s' has no usable key (%s), so the call is refused", cfg.name(), selection);
        return switch (selection) {
            case Selection.OverBudget over -> DefaultLlm.keyBudgetReached(cfg.name(), over.resetsAt());
            case Selection.AddressChanged ignored -> DefaultLlm.keyAddressChanged(cfg.name());
            default -> DefaultLlm.noUsableKey(cfg.name());
        };
    }

    /**
     * The round's own key while it can pay, else the next one of the provider, which becomes the round's key.
     *
     * <p>The recorded key is asked for under THIS provider: the operator may have given the repository another one
     * since the round began, and a key must never go to another provider's URL.
     */
    private Selection keyFor(Round round, UUID provider) {
        Optional<UUID> recorded = keyUse.keyOf(round.reviewId(), round.slot());
        for (int i = 0; i < KEY_TRIES; i++) {
            Optional<PoolMember> same = recorded.flatMap(key -> pool.reselect(provider, key));
            if (same.isPresent()) {
                return new Selection.Chosen(same.orElseThrow());
            }
            Selection picked = pool.selectForProvider(provider);
            if (!(picked instanceof Selection.Chosen chosen)) {
                return picked;
            }
            // Another call of this round may have recorded its key since the read above. The record keeps that one while
            // it can pay, so this call takes it too; when it stopped paying at once, the next try replaces it.
            UUID kept = keyUse.record(round.reviewId(), round.slot(), chosen.member().id());
            if (kept.equals(chosen.member().id())) {
                return picked;
            }
            recorded = Optional.of(kept);
        }
        throw new IllegalStateException("The API key of " + round.reviewId() + " changed at each of " + KEY_TRIES
                + " tries to choose one");
    }

    private String pack(Spend spend, String workspace) {
        LlmProviderConfig cfg = spend.provider();
        String model = spend.model();
        // The parameter dialect lives on the model catalog, keyed by model name;
        // fall back to the classic Chat Completions dialect for uncatalogued models.
        Optional<ModelParamProfile> resolved = models.profileForName(model);
        ModelParamProfile profile = resolved.orElseGet(ModelParamProfile::legacyDefault);
        if (resolved.isEmpty()) {
            // Silent fallback here is exactly what makes "still sends max_tokens" baffling —
            // say so, and point at the fix.
            LOG.warnf("LLM model '%s' is not in the catalog — using the default max_tokens dialect. "
                    + "If this is a reasoning model (o1/o3/gpt-5), register it in Settings → AI providers → Models "
                    + "with output token limit = max_completion_tokens.", model);
        } else {
            LOG.infof("LLM model '%s' resolved: outputTokenParam=%s, supportsTemperature=%s, reasoningEffort=%s",
                    model, profile.outputTokenParam(), profile.supportsTemperature(), profile.reasoningEffort());
        }
        // Every pack site (review, reconcile, reply) carries the same limits; only REVIEW and RECONCILE size by them.
        // A failed read of the Review diff limit packs the lowest limit (24,000), never none (PR 456).
        ReviewInputLimits.Limits limits = inputLimits.forModel(model, cfg.maxTokens());
        // The address comes with the key, from the pick's one statement: the provider's own, read before it, may be old.
        LlmCredential cred = new LlmCredential(cfg.type(), spend.key().baseUrl(), spend.key().apiKey(),
                model, cfg.temperature(), cfg.maxTokens(), profile, limits.maxInputTokens(), limits.diffTokenCap(),
                spend.key().id().toString());
        try {
            return encryption.encryptString(mapper.writeValueAsString(cred), LlmCredential.aad(workspace));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to pack LLM credential for " + workspace, e);
        }
    }
}
