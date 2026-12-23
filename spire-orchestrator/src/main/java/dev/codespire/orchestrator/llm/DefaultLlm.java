package dev.codespire.orchestrator.llm;

import dev.codespire.orchestrator.factory.KeyAddressChangedException;
import dev.codespire.orchestrator.factory.KeyBudgetReachedException;
import dev.codespire.orchestrator.factory.KeyBudgets;

import java.time.Instant;
import java.util.UUID;

/**
 * A review's packed LLM credential, or the reason a paid call must not be made with it.
 *
 * <p><b>One answer rather than two, on purpose.</b> "Resolve the default credential" and "confirm the
 * model can be priced" used to be separate calls, and the second was easy to forget: the review path
 * asked both, while the conversation path resolved a credential and emitted a paid
 * {@code AnswerFollowUp} with no price check at all. Answering both together makes the next emit site
 * guarded by construction instead of by remembering.
 *
 * @param packed       the encrypted credential, null exactly when {@code refusal} is set
 * @param model        the model that would have been spent on; blank when there is no provider to name
 * @param providerName the provider whose key is packed or that a refusal names; blank when neither names one
 * @param keyId        the pool's id of the packed key, never the key itself; null when refused
 * @param refusal      why it must not be spent, null exactly when {@code packed} is set
 * @param resetsAt     when the first budget starts again; set exactly for {@link Refusal#KEY_BUDGET_REACHED}
 */
public record DefaultLlm(String packed, String model, String providerName, UUID keyId, Refusal refusal,
                         Instant resetsAt) {

    /** Why a paid call is refused. Two causes with different fixes, so they are never conflated. */
    public enum Refusal {
        /** No enabled provider is marked as the global default. */
        NO_DEFAULT_PROVIDER,
        /**
         * A default provider exists and no default review model is chosen (the model lives beside the provider, not
         * on it). Refused like a missing provider: there is nothing to spend on until the operator picks one.
         */
        NO_DEFAULT_MODEL,
        /**
         * The default provider names a model the ledger cannot price. Reachable without passing the
         * registry guard: V30 leaves every legacy zero-priced model rateless, so an upgraded
         * deployment is in this state before an operator touches anything.
         */
        MODEL_NOT_PRICEABLE,
        /**
         * The repository names a provider for its reviews and that provider is switched off. Refused
         * rather than falling back to the global default, so the payer never changes silently.
         */
        REPOSITORY_PROVIDER_OFF,
        /**
         * The review's provider has no key that can pay now: each one is refused, resting or switched off, or there is
         * none. Another provider's key never pays instead.
         */
        NO_USABLE_KEY,
        /**
         * No key of the review's provider can pay now, and the first to return is one that spent its budget. Apart from
         * {@link #NO_USABLE_KEY}, because its fix is to raise a budget.
         */
        KEY_BUDGET_REACHED,
        /**
         * No key of the review's provider can pay now, and at least one waits for a check: the provider has another
         * address than the key was accepted at. Its fix is one press of Check.
         */
        KEY_ADDRESS_CHANGED
    }

    private static final String NO_DEFAULT_MODEL_TEXT =
            "No default review model is selected. Choose one in Settings → AI providers → Models.";

    public DefaultLlm {
        if ((packed == null) == (refusal == null)) {
            throw new IllegalArgumentException(
                    "A default LLM is either spendable or refused, never both and never neither");
        }
        if ((refusal == Refusal.KEY_BUDGET_REACHED) != (resetsAt != null)) {
            throw new IllegalArgumentException("A budget refusal, and no other, names when a budget starts again");
        }
        model = model == null ? "" : model;
        providerName = providerName == null ? "" : providerName;
    }

    public static DefaultLlm spendable(String packed, String model) {
        return new DefaultLlm(packed, model, null, null, null, null);
    }

    /** The same credential, naming whose key is packed in it, so a caller can record what a call was sent with. */
    public DefaultLlm paidBy(String provider, UUID key) {
        return new DefaultLlm(packed, model, provider, key, refusal, resetsAt);
    }

    public static DefaultLlm noDefaultProvider() {
        return new DefaultLlm(null, "", null, null, Refusal.NO_DEFAULT_PROVIDER, null);
    }

    public static DefaultLlm noDefaultModel() {
        return new DefaultLlm(null, "", null, null, Refusal.NO_DEFAULT_MODEL, null);
    }

    public static DefaultLlm notPriceable(String model) {
        return new DefaultLlm(null, model, null, null, Refusal.MODEL_NOT_PRICEABLE, null);
    }

    public static DefaultLlm repositoryProviderOff(String providerName) {
        return new DefaultLlm(null, "", providerName, null, Refusal.REPOSITORY_PROVIDER_OFF, null);
    }

    public static DefaultLlm noUsableKey(String providerName) {
        return new DefaultLlm(null, "", providerName, null, Refusal.NO_USABLE_KEY, null);
    }

    public static DefaultLlm keyBudgetReached(String providerName, Instant resetsAt) {
        return new DefaultLlm(null, "", providerName, null, Refusal.KEY_BUDGET_REACHED, resetsAt);
    }

    public static DefaultLlm keyAddressChanged(String providerName) {
        return new DefaultLlm(null, "", providerName, null, Refusal.KEY_ADDRESS_CHANGED, null);
    }

    public boolean isSpendable() {
        return refusal == null;
    }

    /**
     * Whether the provider's keys are the reason. Before anything was paid for, such a refusal ends the review
     * {@code refused}: a key can stop paying in the middle of a round, and the review must not wait for one that may
     * never come back.
     */
    public boolean isKeyRefusal() {
        return refusal != null && switch (refusal) {
            case NO_USABLE_KEY, KEY_BUDGET_REACHED, KEY_ADDRESS_CHANGED -> true;
            case NO_DEFAULT_PROVIDER, NO_DEFAULT_MODEL, MODEL_NOT_PRICEABLE, REPOSITORY_PROVIDER_OFF -> false;
        };
    }

    /**
     * One line for the review timeline, so a skipped paid call is visible where the operator is already
     * looking. Both emit sites take it from here, so they cannot describe the same refusal differently.
     */
    public String detail() {
        if (refusal == null) {
            return "";
        }
        return switch (refusal) {
            case NO_DEFAULT_PROVIDER -> "no default LLM provider configured";
            case NO_DEFAULT_MODEL -> NO_DEFAULT_MODEL_TEXT;
            case MODEL_NOT_PRICEABLE -> "model '" + model + "' has no usable pricing";
            case REPOSITORY_PROVIDER_OFF -> "repository LLM provider '" + providerName + "' is switched off";
            case NO_USABLE_KEY -> "provider_key_unavailable: LLM provider '" + providerName
                    + "' has no API key that can pay now";
            case KEY_BUDGET_REACHED -> KeyBudgetReachedException.REASON + ": " + budgetSentence();
            case KEY_ADDRESS_CHANGED -> KeyAddressChangedException.REASON + ": " + addressSentence();
        };
    }

    /** The same fact as a dashboard note, naming the fix — a silent skip is what this project got burned by. */
    public String note() {
        if (refusal == null) {
            return "";
        }
        return switch (refusal) {
            case NO_DEFAULT_PROVIDER ->
                    "No default LLM provider configured — register one in Settings → AI providers.";
            case NO_DEFAULT_MODEL -> NO_DEFAULT_MODEL_TEXT;
            case MODEL_NOT_PRICEABLE -> "Model '" + model + "' has no usable pricing — set input and"
                    + " output rates in Settings → AI providers → Models, or mark it UNMETERED if it is"
                    + " self-hosted.";
            case REPOSITORY_PROVIDER_OFF -> "This repository reviews with LLM provider '" + providerName
                    + "', which is switched off — choose another provider in the repository's settings.";
            case NO_USABLE_KEY -> "LLM provider '" + providerName + "' has no API key that can pay now. Add a key, or"
                    + " switch on or check an existing one, in Settings → AI providers.";
            case KEY_BUDGET_REACHED -> budgetSentence() + " Budgets are in Settings → AI providers.";
            case KEY_ADDRESS_CHANGED -> addressSentence();
        };
    }

    private String budgetSentence() {
        return KeyBudgets.noKeyUsable(keyOfProvider(), resetsAt);
    }

    private String addressSentence() {
        return KeyAddressChangedException.noKeyUsable(keyOfProvider());
    }

    private String keyOfProvider() {
        return "API key of LLM provider '" + providerName + "'";
    }
}
