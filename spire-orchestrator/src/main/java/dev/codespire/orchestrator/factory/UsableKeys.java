package dev.codespire.orchestrator.factory;

/**
 * When an API key may pay for a call, in SQL and once. The pool's three picks, {@link PoolHealth} and the count of
 * usable keys on a provider all read it, so a screen cannot show a key as usable that no pick would take.
 *
 * <p>Each fragment reads two aliases: {@code k} is {@code harness_credential} and {@code p} is the key's
 * {@code llm_provider}.
 */
public final class UsableKeys {

    /**
     * A live API key whose provider is switched on. {@code API_KEY} is a containment boundary, not a filter: a
     * subscription row holds a whole sign-in file, and only {@link HarnessCredentialPool#selectSubscription} hands one
     * out, to a caller that removes its refresh token.
     */
    public static final String OF_SWITCHED_ON_PROVIDER = "k.auth_mode = 'API_KEY' AND k.erased_at IS NULL AND p.enabled";

    /**
     * A key that can pay now: also switched on itself, not refused, not resting and under its budget. The budget is
     * read from the ledger each time, so a raised budget or a new period returns the key with no other write. Two picks
     * at the same moment can both see a key just under its budget; the overrun is accepted.
     */
    public static final String USABLE = OF_SWITCHED_ON_PROVIDER + " AND k.enabled AND k.rejected_at IS NULL"
            + " AND (k.rate_limited_until IS NULL OR k.rate_limited_until <= now()) AND NOT " + KeyBudgets.REACHED;

    /**
     * The key's provider is the vendor's own API. A harness calls that host whatever the provider's URL says, so a
     * gateway's key would be sent to the vendor, refused there, and marked refused for reviews too.
     */
    public static final String AT_VENDOR_HOST = "provider_base_url(p.type, p.base_url) = provider_base_url(p.type, '')";

    private UsableKeys() {
    }
}
