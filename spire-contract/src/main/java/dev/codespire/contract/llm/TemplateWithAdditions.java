package dev.codespire.contract.llm;

import java.util.List;
import java.util.Set;

/**
 * A prompt template together with the lens additions a review at its scope receives (review quality increment 2b),
 * and the repository agents selected for the review (review agents, spec §1), so a render, a preview or a budget takes
 * one argument. Additions and agents apply to REVIEW only; other kinds ignore them. Null additions or agents are none.
 *
 * <p>{@code lenses} are the built-in lenses the REVIEW system text shows; null is all four, every review before
 * separate agents (review agents, increment 2). A combined call whose built-ins run alone shows fewer.
 */
public record TemplateWithAdditions(PromptTemplate template, LensAdditions additions, List<AgentPrompt> agents,
                                    Set<String> lenses) {

    public TemplateWithAdditions {
        if (template == null) {
            throw new IllegalArgumentException("TemplateWithAdditions.template is required");
        }
        additions = additions == null ? LensAdditions.NONE : additions;
        agents = agents == null ? List.of() : List.copyOf(agents);
        lenses = lenses == null ? Set.copyOf(AgentPrompts.BUILT_IN_ORDER) : Set.copyOf(lenses);
    }

    /** A template with lens additions, these repository agents and every built-in lens. */
    public TemplateWithAdditions(PromptTemplate template, LensAdditions additions, List<AgentPrompt> agents) {
        this(template, additions, agents, null);
    }

    /** A template with lens additions and no repository agents. */
    public TemplateWithAdditions(PromptTemplate template, LensAdditions additions) {
        this(template, additions, List.of());
    }

    /** A template with no lens additions. */
    public static TemplateWithAdditions of(PromptTemplate template) {
        return new TemplateWithAdditions(template, LensAdditions.NONE);
    }

    /** The same template, additions and lenses with these repository agents. */
    public TemplateWithAdditions withAgents(List<AgentPrompt> replacement) {
        return new TemplateWithAdditions(template, additions, replacement, lenses);
    }

    /** The same template, additions and agents showing only these built-in lenses. */
    public TemplateWithAdditions withLenses(Set<String> replacement) {
        return new TemplateWithAdditions(template, additions, agents, replacement);
    }

    public PromptKind kind() {
        return template.kind();
    }

    /** The full system message: the editable system text, then everything locked after it. */
    public String system() {
        String locked = template.kind() == PromptKind.REVIEW ? AgentPrompts.lockedReviewText(additions, agents, lenses)
                : PromptCatalog.lockedText(template.kind(), additions);
        return template.system() + "\n\n" + locked;
    }

    /**
     * A separate review agent's system message (review agents, increment 2): the editable system text, the locked
     * agent-mode text, then the REVIEW suffix that asks for the agent field. It names no agent and holds no lens, so it
     * is the same for every agent of a review; the agent's own text is its prompt's tail.
     */
    public String agentSystem() {
        return template.system() + "\n\n" + AgentModePrompts.AGENT_MODE + "\n\n" + AgentPrompts.reviewSuffix();
    }
}
