package dev.codespire.contract.llm;

import java.util.function.Function;

/**
 * The operator's lines added under each locked lens base of the REVIEW prompt (review quality increment 2b), resolved
 * for one repository: its own row, else the global row, else nothing. Each value is stripped; null is empty. It rides
 * {@code GenerateReview} to the review worker, and the orchestrator composes it into a harness prompt.
 */
public record LensAdditions(String security, String correctness, String rules, String tests) {

    /** No additions: the lens bases alone. */
    public static final LensAdditions NONE = new LensAdditions("", "", "", "");

    public LensAdditions {
        security = clean(security);
        correctness = clean(correctness);
        rules = clean(rules);
        tests = clean(tests);
    }

    /** Builds the additions from the text each lens kind resolves to. */
    public static LensAdditions from(Function<PromptKind, String> textOf) {
        return new LensAdditions(textOf.apply(PromptKind.LENS_SECURITY), textOf.apply(PromptKind.LENS_CORRECTNESS),
                textOf.apply(PromptKind.LENS_RULES), textOf.apply(PromptKind.LENS_TESTS));
    }

    /** The addition for one lens kind. */
    public String of(PromptKind lensKind) {
        return switch (lensKind) {
            case LENS_SECURITY -> security;
            case LENS_CORRECTNESS -> correctness;
            case LENS_RULES -> rules;
            case LENS_TESTS -> tests;
            case REVIEW, RECONCILE, FOLLOWUP -> throw new IllegalArgumentException(lensKind + " is not a lens");
        };
    }

    private static String clean(String text) {
        return text == null ? "" : text.strip();
    }
}
