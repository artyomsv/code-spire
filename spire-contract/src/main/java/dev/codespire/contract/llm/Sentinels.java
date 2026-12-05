package dev.codespire.contract.llm;

/**
 * The one rule for fence sentinels in text that is not ours, shared by the API prompt renderer, the harness input files
 * and the repository agents' text (review agents, spec §1), so each keeps the same spelling.
 */
public final class Sentinels {

    private Sentinels() {
    }

    /**
     * Neutralizes fence-sentinel occurrences inside text that is not ours, so a value containing
     * "END_UNTRUSTED_DATA" cannot open or close a fence (security review finding M1). The dash variant reads the same
     * for review purposes but never matches the real sentinels.
     */
    public static String neutralize(String text) {
        return text == null ? "" : text.replace("UNTRUSTED_DATA", "UNTRUSTED-DATA");
    }
}
