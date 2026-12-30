package dev.codespire.harness.codex;

import dev.codespire.harness.HarnessInvocation;

/**
 * Codex's calls a run never needs, switched off. The replay tool sets the same switches
 * ({@code PRODUCT_REVIEW_SWITCHES} in {@code tools/review-eval/lib.mjs}): change both together.
 */
final class CodexExtraCalls {

    /**
     * Off for every run. Measured live on the dev stack on 2026-11-01 (design "After step 2"): plugins call
     * {@code github.com}, {@code api.github.com} and {@code chatgpt.com}, and analytics calls {@code ab.chatgpt.com}.
     * Off, the hosts a run declares are only the ones its model needs.
     */
    private static final String EVERY_RUN = " -c features.plugins=false -c analytics.enabled=false";

    /**
     * A seat also calls the apps endpoints (measured the same day), and since codex-cli 0.180.0 its feature gates
     * ({@code POST /backend-api/wham/statsig/bootstrap}, measured 2026-12-30); a key run was never seen to call either.
     * 0.174.0 and 0.177.4 accept both keys, so an older agent image runs with them too.
     */
    private static final String SEAT_RUN = " -c features.apps=false -c features.statsig_gates=false";

    private CodexExtraCalls() {
    }

    /** The flags for this run's command line; a seat run also switches off apps and feature gates. */
    static String off(HarnessInvocation invocation) {
        return CodexLogin.isSeat(invocation) ? EVERY_RUN + SEAT_RUN : EVERY_RUN;
    }
}
