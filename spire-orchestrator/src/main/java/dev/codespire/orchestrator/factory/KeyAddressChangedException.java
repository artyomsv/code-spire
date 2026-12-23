package dev.codespire.orchestrator.factory;

/**
 * No API key that could pay for a run can be used now, and at least one only waits for a check: its provider has another
 * address than the key was accepted at. An {@link IllegalStateException} whose message is the stable token
 * {@link #REASON}, as {@link KeyBudgetReachedException} has one; {@link #runRefusal()} is the sentence.
 */
public final class KeyAddressChangedException extends IllegalStateException {

    public static final String REASON = "key_address_changed";

    private final String vendor;

    /** @param vendor the key kind the run asked for ({@code harness_credential.type}) */
    public KeyAddressChangedException(String vendor) {
        super(REASON);
        this.vendor = vendor;
    }

    /** The sentence a refused run carries. */
    public String runRefusal() {
        return noKeyUsable(vendor + " key");
    }

    /** @param key what was looked for, such as {@code "openai key"}; the one sentence for a run, a review and the bell */
    public static String noKeyUsable(String key) {
        return "No " + key + " can be used now: the address of its provider changed, and a key is not sent to a new"
                + " address before you check it. Press Check on the key in Settings → AI providers.";
    }
}
