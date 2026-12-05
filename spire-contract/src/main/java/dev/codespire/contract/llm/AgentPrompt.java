package dev.codespire.contract.llm;

/**
 * A repository agent as a review prompt shows it (review agents, spec §1): its name and its instructions, which go
 * under a locked lead after the built-in lenses.
 */
public record AgentPrompt(String name, String body) {

    /** Never the body: it is the repository's content. */
    @Override
    public String toString() {
        return "AgentPrompt[" + name + ", " + (body == null ? 0 : body.length()) + " chars]";
    }
}
