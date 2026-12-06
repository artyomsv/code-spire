package dev.codespire.orchestrator.repository;

import dev.codespire.contract.review.ReviewDepth;

import java.util.Locale;

/**
 * A repository's "Review depth" (V130) as sent. Its own class because {@link ReviewDepth} is a wire type in the
 * framework-free contract, where an input's refusal text does not belong.
 */
public final class ReviewDepthInput {

    private ReviewDepthInput() {
    }

    /**
     * The stored form of an input value, or null when none was sent (create: {@link ReviewDepth#DEFAULT}; update: keep).
     *
     * @throws IllegalArgumentException for any other value, so the resource answers 400 with the reason
     */
    public static String normalize(String value) {
        if (value == null) return null;
        try {
            return ReviewDepth.valueOf(value.strip().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("Review depth: choose ECONOMY, STANDARD or THOROUGH, not " + value);
        }
    }
}
