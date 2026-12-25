package dev.codespire.orchestrator.work;

import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.factory.KeyAddressChangedException;
import dev.codespire.orchestrator.factory.KeyBudgetReachedException;
import dev.codespire.orchestrator.factory.ToolchainImages;
import java.util.Set;

/**
 * The refusal a work item is stopped with when its build could not be assembled.
 *
 * <p>Every cause used to collapse into {@code build_configuration_unavailable}: a missing factory
 * account, an exhausted credential pool, a deployment over its cap and a model with no rate for a type
 * the harness reports all read the same on the item's page. An approved plan would stop with one word
 * and nothing to act on. The assembly already names the rule that refused, so a name this screen
 * knows is kept, and anything else stays the old word rather than putting an exception's prose — which
 * can carry a forge's response body — on a page.
 */
final class WorkRunAssemblyRefusals {

    private static final String UNNAMED = "build_configuration_unavailable";

    /** Reasons the dashboard has a sentence for, and which carry no payload at all. */
    private static final Set<String> NAMED = Set.of(
            "factory_account_unavailable", "harness_credential_unavailable", "deployment_spend_cap_reached",
            KeyAddressChangedException.REASON,
            // Its own token since 2026-12-02: a call cap reported as the spend cap sent the operator to the wrong field.
            "deployment_call_cap_reached",
            "model_pricing_unavailable", "model_disabled", "catalogue_unavailable",
            "model_not_run_by_harness", "effort_not_offered", "effort_unverifiable", ToolchainImages.UNCONFIGURED,
            "subscription_unavailable", "subscription_unreadable", "subscription_resting",
            // A harness that may not be paid with a seat or may not build (harness reviews 3b).
            HarnessPolicy.SUBSCRIPTION_NOT_ALLOWED, HarnessPolicy.HARNESS_REVIEWS_ONLY,
            // A plan step whose start is gone (M4 slice 3, decision 11); Retry refuses it first, so this is the race behind it.
            WorkStepAssembly.CHECKPOINT_LOST);

    /** The one MESSAGE that carries a payload: "model_pricing_incomplete:CACHED_INPUT,REASONING". */
    private static final String PRICING = "model_pricing_incomplete";

    private WorkRunAssemblyRefusals() {}

    /**
     * Matching is EXACT, and the one payload is parsed rather than trusted. A prefix match would let
     * any text after the first colon through into a durable item reason and onto a page — today's
     * producers emit fixed literals, but "today's producers are safe" is not a boundary.
     */
    static String reasonOf(RuntimeException failure) {
        // "key_budget_reached:2027-01-01": the item's page has no second call to make for the day. It is this
        // service's own date, so the message, which a caller writes, still brings no text of its own.
        if (failure instanceof KeyBudgetReachedException reached) {
            return KeyBudgetReachedException.REASON + ":" + reached.resetDay();
        }
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return UNNAMED;
        if (NAMED.contains(message)) return message;
        if (!message.startsWith(PRICING + ":")) return UNNAMED;
        String[] types = message.substring(PRICING.length() + 1).split(",", -1);
        if (types.length == 0) return UNNAMED;
        for (String type : types) {
            try {
                if (TokenType.valueOf(type) == TokenType.TOTAL) return UNNAMED;
            } catch (IllegalArgumentException notAType) {
                return UNNAMED;
            }
        }
        return message;
    }
}
