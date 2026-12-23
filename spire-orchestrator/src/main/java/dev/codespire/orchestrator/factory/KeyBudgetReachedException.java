package dev.codespire.orchestrator.factory;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * No API key that could pay for a run can be used now, and the first to return is one that spent its budget. An
 * {@link IllegalStateException} whose message is the stable token {@link #REASON}, as {@link SeatsRestingException} has
 * one; a caller that can show more reads {@link #runRefusal()} or {@link #resetDay()}.
 */
public final class KeyBudgetReachedException extends IllegalStateException {

    public static final String REASON = "key_budget_reached";

    private final String vendor;
    private final Instant resetsAt;

    /** @param vendor the key kind the run asked for ({@code harness_credential.type}) */
    public KeyBudgetReachedException(String vendor, Instant resetsAt) {
        super(REASON);
        this.vendor = vendor;
        this.resetsAt = resetsAt;
    }

    /** The day the first budget starts again. A reset is at midnight UTC, so the day says it all. */
    public LocalDate resetDay() {
        return LocalDate.ofInstant(resetsAt, ZoneOffset.UTC);
    }

    /** The sentence a refused run carries. */
    public String runRefusal() {
        return KeyBudgets.noKeyUsable(vendor + " key", resetsAt);
    }
}
