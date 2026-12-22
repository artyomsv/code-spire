package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.FindingsVerified;
import dev.codespire.contract.event.IntegrationEvent.FollowUpGenerated;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.llm.ReviewKeyUse;
import dev.codespire.orchestrator.llm.ReviewSpend;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import org.jboss.logging.Logger;

import java.util.Optional;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Prices the paid calls of a review's API path and appends them to the ledger (ADR-023), each with the API key that
 * paid. The answer names that key ({@link ModelUsage#paidBy}), because a round can change its key while a call is out,
 * and a worker answers a repeated call from its store. The key recorded in {@link ReviewKeyUse} is read only for an
 * answer that names none: a worker older than the field.
 */
final class ReviewCharges {

    private static final Logger LOG = Logger.getLogger(ReviewCharges.class);

    record Sources(ReviewProjection projection, LlmModelRegistry models, ReviewKeyUse keyUse) {
    }

    /**
     * Which paid call this is. {@code slot} is {@link CallRefs#reviewSlot} for a review or reconcile
     * call and {@link CallRefs#followUpSlot} for a follow-up — between them these carry the worker's
     * whole idempotency identity, so the ref derived from one is stable across redelivery and distinct
     * across genuinely separate calls.
     */
    record Call(String reviewId, String slot, ChargeKind kind) {
    }

    private final Sources sources;

    ReviewCharges(Sources sources) {
        this.sources = sources;
    }

    /**
     * The paid calls one {@code ReviewGenerated} stands for: the review call, and the ADR-019 reconcile
     * call when a follow-up commit triggered one. Each is charged to the run that sent it, so a result
     * delivered again after the next run started is the call it always was.
     *
     * @param currentRun read only for an answer that names no run, from an older worker
     */
    void generated(ReviewGenerated e, IntSupplier currentRun) {
        ModelUsage reviewUsage = e.result().usage();
        if (reviewUsage == null && !ReviewResult.NO_CALL_SUMMARY.equals(e.result().summary())) {
            // A no-call Re-run (round-aware re-review, slice 3) paid for nothing and is not a defect.
            // Any other result without usage is one: TokenUsageMapper always answers a ModelUsage (a null input
            // yields an unreconciled TOTAL). It is not charged, because llm_charge.model is NOT NULL and a blank
            // model would render the review's real spend as "no charges recorded yet". A WARN, because recording
            // nothing quietly would hide it behind an empty cost card.
            LOG.warnf("No usage on ReviewGenerated for %s — no charge recorded; the worker"
                    + " emitted a result without token accounting", e.reviewId());
        }
        IntSupplier answered = () -> e.run() != null ? e.run() : currentRun.getAsInt();
        if (reviewUsage != null) {
            String slot = CallRefs.reviewSlot(e.commit(), runOf(reviewUsage, answered));
            charge(new Call(e.reviewId(), slot, ChargeKind.REVIEW), reviewUsage);
        }
        if (e.reconcileUsage() != null) {
            String slot = CallRefs.reviewSlot(e.commit(), runOf(e.reconcileUsage(), answered));
            charge(new Call(e.reviewId(), slot, ChargeKind.RECONCILE), e.reconcileUsage());
        }
    }

    /**
     * The run that paid for a call. Its usage names it, because a worker answers a later run from its store: that answer
     * holds an earlier run's call, and under the later run's slot it would be charged twice.
     *
     * @param answered the run the answer was sent for, when the usage names none (an older worker, or an older store)
     */
    static int runOf(ModelUsage usage, IntSupplier answered) {
        return usage.run() != null ? usage.run() : answered.getAsInt();
    }

    /** The verify call one {@code FindingsVerified} stands for (7c), in the same run slot as its review call. */
    void verified(FindingsVerified e) {
        if (e.verifyUsage() == null) {
            return; // no call was paid for: nothing to check, or the call failed before it answered
        }
        // The run that sent the call, carried on the answer: a replay after the next run started keeps its slot.
        String slot = CallRefs.reviewSlot(e.commit(), runOf(e.verifyUsage(), e::run));
        charge(new Call(e.reviewId(), slot, ChargeKind.VERIFY), e.verifyUsage());
    }

    /**
     * A reply's call. Thread AND triggering comment: the worker claims on the pair, so a follow-up's ledger identity
     * has to be the pair too or turn 2 is dropped as turn 1's redelivery.
     */
    void followUp(FollowUpGenerated e) {
        if (e.usage() == null) {
            return;
        }
        String slot = CallRefs.followUpSlot(e.threadRef().value(), e.triggeringCommentId());
        charge(new Call(e.reviewId(), slot, ChargeKind.FOLLOWUP), e.usage());
    }

    void charge(Call call, ModelUsage usage) {
        charge(call, usage, () -> sources.keyUse().keyOf(call.reviewId(), call.slot()));
    }

    /** @param recorded the key kept for this call, for an answer that names none */
    void charge(Call call, ModelUsage usage, Supplier<Optional<UUID>> recorded) {
        String key = usage.paidBy() != null ? usage.paidBy() : recorded.get().map(UUID::toString).orElse(null);
        sources.projection().recordCharges(ChargeCall.forReview(new ReviewSpend(call.reviewId(),
                CallRefs.of(call.reviewId(), call.slot(), call.kind()), call.kind(), key), usage.model(),
                sources.models().priceCall(usage.model(), usage)));
    }
}
