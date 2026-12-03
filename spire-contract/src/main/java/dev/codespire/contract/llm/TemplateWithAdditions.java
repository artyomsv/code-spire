package dev.codespire.contract.llm;

/**
 * A prompt template together with the lens additions a review at its scope receives (review quality increment 2b),
 * so a render, a preview or a budget takes one argument instead of two. Additions apply to REVIEW only; other kinds
 * ignore them. Null additions are none.
 */
public record TemplateWithAdditions(PromptTemplate template, LensAdditions additions) {

    public TemplateWithAdditions {
        if (template == null) {
            throw new IllegalArgumentException("TemplateWithAdditions.template is required");
        }
        additions = additions == null ? LensAdditions.NONE : additions;
    }

    /** A template with no lens additions. */
    public static TemplateWithAdditions of(PromptTemplate template) {
        return new TemplateWithAdditions(template, LensAdditions.NONE);
    }

    public PromptKind kind() {
        return template.kind();
    }

    /** The full system message: the editable system text, then everything locked after it. */
    public String system() {
        return template.system() + "\n\n" + PromptCatalog.lockedText(template.kind(), additions);
    }
}
