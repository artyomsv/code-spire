package dev.codespire.contract.llm;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * The operator-editable prompt kinds. {@code slug} is the API/DB key.
 *
 * <p>The three call kinds (REVIEW, RECONCILE, FOLLOWUP) are whole prompts. The four {@code LENS_*} kinds are lens
 * additions: lines an operator adds under one locked lens base of the REVIEW prompt (review quality increment 2b).
 * Their text is the row's system field; they have no body and no variables.
 */
public enum PromptKind {
    REVIEW("review"),
    RECONCILE("reconcile"),
    FOLLOWUP("followup"),
    LENS_SECURITY("lens-security"),
    LENS_CORRECTNESS("lens-correctness"),
    LENS_RULES("lens-rules"),
    LENS_TESTS("lens-tests");

    private final String slug;

    PromptKind(String slug) {
        this.slug = slug;
    }

    public String slug() {
        return slug;
    }

    /** True for the four lens additions, false for the three call kinds. */
    public boolean isLensAddition() {
        return switch (this) {
            case REVIEW, RECONCILE, FOLLOWUP -> false;
            case LENS_SECURITY, LENS_CORRECTNESS, LENS_RULES, LENS_TESTS -> true;
        };
    }

    public static PromptKind fromSlug(String slug) {
        for (PromptKind kind : values()) {
            if (kind.slug.equals(slug)) {
                return kind;
            }
        }
        throw new IllegalArgumentException("Unknown prompt kind '" + slug + "' (expected one of: "
                + Arrays.stream(values()).map(PromptKind::slug).collect(Collectors.joining(", ")) + ")");
    }
}
