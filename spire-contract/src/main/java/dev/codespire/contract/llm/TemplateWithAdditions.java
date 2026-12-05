package dev.codespire.contract.llm;

import java.util.List;

/**
 * A prompt template together with the lens additions a review at its scope receives (review quality increment 2b),
 * and the repository agents selected for the review (review agents, spec §1), so a render, a preview or a budget takes
 * one argument. Additions and agents apply to REVIEW only; other kinds ignore them. Null additions or agents are none.
 */
public record TemplateWithAdditions(PromptTemplate template, LensAdditions additions, List<AgentPrompt> agents) {

    public TemplateWithAdditions {
        if (template == null) {
            throw new IllegalArgumentException("TemplateWithAdditions.template is required");
        }
        additions = additions == null ? LensAdditions.NONE : additions;
        agents = agents == null ? List.of() : List.copyOf(agents);
    }

    /** A template with lens additions and no repository agents. */
    public TemplateWithAdditions(PromptTemplate template, LensAdditions additions) {
        this(template, additions, List.of());
    }

    /** A template with no lens additions. */
    public static TemplateWithAdditions of(PromptTemplate template) {
        return new TemplateWithAdditions(template, LensAdditions.NONE);
    }

    /** The same template and additions with these repository agents. */
    public TemplateWithAdditions withAgents(List<AgentPrompt> replacement) {
        return new TemplateWithAdditions(template, additions, replacement);
    }

    public PromptKind kind() {
        return template.kind();
    }

    /** The full system message: the editable system text, then everything locked after it. */
    public String system() {
        String locked = template.kind() == PromptKind.REVIEW ? AgentPrompts.lockedReviewText(additions, agents)
                : PromptCatalog.lockedText(template.kind(), additions);
        return template.system() + "\n\n" + locked;
    }
}
