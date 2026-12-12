package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.ForgeBodyLimit;

/**
 * The model's own summary as a posted body carries it (artyomsv/code-spire#529): cut at a fixed cap, so the finding
 * lists rendered after it, which are posted nowhere else, are never what a forge's limit cuts.
 */
final class ModelSummary {

    /** The most of the summary a body keeps, in UTF-8 bytes. */
    static final int CAP_BYTES = 20_000;

    private ModelSummary() {
    }

    /** {@code summary} as the body carries it; empty when the model gave none. */
    static String capped(String summary) {
        return summary == null ? "" : ForgeBodyLimit.capped(summary, CAP_BYTES, "summary");
    }
}
