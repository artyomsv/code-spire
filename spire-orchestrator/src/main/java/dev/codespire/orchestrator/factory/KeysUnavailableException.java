package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunFailureCause;

/**
 * No API key can pay for a run now, for a reason other than a budget or a changed address. An
 * {@link IllegalStateException} whose message is the stable token {@link #REASON}, as {@link KeyBudgetReachedException}
 * has one; {@link #runRefusal(String)} is the sentence.
 */
public final class KeysUnavailableException extends IllegalStateException {

    public static final String REASON = "harness_credential_unavailable";

    private final String harness;
    private final transient HarnessCredentialPool.Selection why;

    KeysUnavailableException(String harness, HarnessCredentialPool.Selection why) {
        super(REASON);
        this.harness = harness;
        this.why = why;
    }

    /** @param run what was to call the model, such as {@code "a fix run"} */
    public String runRefusal(String run) {
        return switch (why) {
            case HarnessCredentialPool.Selection.Resting resting -> "No harness credential is available; capacity returns at "
                    + SeatSentences.utc(resting.capacityReturnsAt()) + "."
                    + (resting.rejected() == 0 ? "" : " Some keys were refused outright and will not come back without a new key.");
            // The words of the run page and of the review page, so one cause does not read as two.
            case HarnessCredentialPool.Selection.AllRejected ignored -> RunFailureCause.describe("ALL_CREDENTIALS_EXHAUSTED")
                    + ": every one that could pay for " + run + " was refused by its provider, and nothing recovers on its own."
                    + " An operator must replace them in Settings → AI providers.";
            default -> HarnessKeys.noKeySentence(harness, run);
        };
    }
}
