package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.orchestrator.factory.ProviderKeyChecks;
import dev.codespire.orchestrator.factory.ProviderKeyChecks.KeyProvider;
import dev.codespire.orchestrator.factory.ProviderKeyChecks.StoredKey;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.LlmKeyValidator;
import dev.codespire.orchestrator.llm.ReviewKeyUse;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.IntSupplier;

/**
 * Takes a refused API key out of the pool after a review failed on it. The review worker does not say that a vendor
 * refused an LLM key, so the vendor is asked about the failed call's key, with a request that costs nothing. Without
 * this, a dead key of a two-key provider would fail every second review.
 *
 * <p>Only a 401 marks a key, the rule {@code RunCredentialFeedback} has for runs. A 403 can be about this server's
 * address or region, or about the listing the check asks for, and nobody asked for this check: marking on it would
 * empty the pool that builds share. It is logged. An outage, and a check that fails itself, change nothing.
 *
 * <p>Nobody asked for this check, so it sends a secret only where a pick could: the key is on, and it was accepted at the
 * address its provider has now. An operator who switched a key off, or moved its provider, gets no request made with it.
 */
@ApplicationScoped
public class ReviewKeyFeedback {

    private static final Logger LOG = Logger.getLogger(ReviewKeyFeedback.class);

    /** The phase of a failure that can come from the key: the review worker's own model calls, except an agent's. */
    static final String GENERATE = "generate";

    private static final int UNAUTHORIZED = 401;

    private static final int FORBIDDEN = 403;

    @Inject
    ReviewKeyUse keyUse;

    @Inject
    ProviderKeyChecks keys;

    @Inject
    LlmKeyValidator validator;

    /**
     * Off the results consumer, which is ordered per partition: the vendor may take seconds to answer, and every other
     * review of the partition would wait. A test runs it on the caller.
     */
    Executor checks = task -> Thread.ofVirtual().name("review-key-check").start(task);

    /**
     * A review failed in {@link #GENERATE}: checks the key its call was sent with. The round's key is checked only for
     * an older worker that names none, and nothing for a run that cannot be read. Never throws.
     *
     * @param run the review's current run, or {@link ReviewRuns#UNKNOWN_RUN}
     */
    void generateFailed(ReviewFailed failed, IntSupplier run) {
        if (failed.llmKeyId() != null) {
            inBackground(failed.reviewId(), () -> check(UUID.fromString(failed.llmKeyId())));
            return;
        }
        int current = run.getAsInt();
        if (current != ReviewRuns.UNKNOWN_RUN) {
            generateFailed(failed.reviewId(), CallRefs.reviewSlot(failed.commit(), current));
        }
    }

    /** Checks the key recorded for a round, in the background. Never throws. */
    public void generateFailed(String reviewId, String slot) {
        inBackground(reviewId, () -> keyUse.keyOf(reviewId, slot).ifPresent(this::check));
    }

    /**
     * Every agent of a round answered or failed: checks the key of each call that failed, once for each key, in the
     * background. An agent that was never sent says nothing about a key. Never throws.
     */
    void agentsFailed(FanOutKey round, List<FailedAgent> failed) {
        List<String> agents = failed.stream().filter(AgentFailureReasons::callFailed).map(FailedAgent::agent).toList();
        if (agents.isEmpty()) {
            return;
        }
        inBackground(round.reviewId(), () -> agents.stream()
                .flatMap(agent -> AgentCallKeys.of(keyUse, round, agent).stream())
                .distinct()
                .forEach(key -> guarded(round.reviewId(), () -> check(key)))); // one failed check never skips the next
    }

    private void inBackground(String reviewId, Runnable check) {
        guarded(reviewId, () -> checks.execute(() -> guarded(reviewId, check)));
    }

    private static void guarded(String reviewId, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            LOG.warnf(e, "The API key of %s could not be checked", reviewId);
        }
    }

    /** The key and its provider's address are one read, so the secret goes nowhere else. No connection is held after it. */
    void check(UUID keyId) {
        Optional<StoredKey> found = keys.stored(keyId).filter(StoredKey::mayBeProbed);
        Optional<String> secret = found.flatMap(keys::secretOf);
        if (secret.isEmpty()) {
            // Off, or its provider moved; erased; or unreadable, which the pool marks at the next pick.
            return;
        }
        StoredKey stored = found.orElseThrow();
        KeyProvider provider = stored.provider();
        LlmKeyValidator.CheckOutcome outcome =
                validator.check(provider.type(), provider.baseUrl(), secret.orElseThrow());
        if (outcome.status() == FORBIDDEN) {
            LOG.warnf("The vendor answered HTTP 403 to a check of API key \"%s\" of LLM provider \"%s\" after a review"
                    + " failed; the key stays in use, so check it if reviews keep failing",
                    stored.label(), provider.name());
        }
        // Recorded only while the row holds the secret that was checked, at the address it was checked at.
        if (outcome.status() == UNAUTHORIZED && keys.recordRefused(stored)) {
            LOG.warnf("API key %s was refused by its vendor (HTTP %d) after a review failed; it leaves the pool", keyId,
                    outcome.status());
        }
    }
}
