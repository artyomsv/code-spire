package dev.codespire.contract.llm;

/**
 * A rendered prompt. Untrusted content (diffs, PR text, retrieved context) is
 * fenced/labeled inside {@code user} as data-not-instructions; {@code system}
 * is never assembled from untrusted content (SECURITY.md, LLM threat model).
 *
 * <p>{@code tail} is the text a separate review agent reads last (review agents, increment 2): its lens or its
 * instructions, sent after {@code user} as its own message so that {@code system} and {@code user}, shared by every
 * agent of a review, form a prefix a provider's cache can serve. Null on every other prompt, which is then exactly the
 * two messages it always was.
 */
public record Prompt(String system, String user, String tail) {

    /** A prompt with no tail: every prompt but a separate review agent's. */
    public Prompt(String system, String user) {
        this(system, user, null);
    }
}
