package dev.codespire.contract.review;

/**
 * One review finding. {@code message}/{@code suggestion} may quote source code
 * — they are encrypted at rest in read models (DATA-MODEL.md §5, ADR-014).
 * {@code suggestion} is a proposed replacement, nullable; it is rendered as a
 * suggestion the human accepts, never auto-applied (SECURITY.md).
 *
 * <p>{@code category} is nullable and is the dimension learned memory groups on (P4, ADR-027). Null
 * means the model did not supply one — which happens for real, not just in theory: prompts are
 * operator-customizable per repository since E16, so a customized {@code REVIEW} template does not
 * ask for the field, and every value stored before this component existed has none either. Those
 * findings degrade to severity-and-path grouping rather than failing.
 *
 * <p>{@code rule} is nullable: the repository rule file a finding says it breaks ({@code .codespire} or
 * {@code .codespire.d/<name>.md}, review quality increment 4b). It is model text, so the review worker resolves it
 * against the files it delivered before it caps the severity; an unknown name counts as non-blocking.
 */
public record Finding(String path, LineRange range, Severity severity, FindingCategory category,
                      String message, String suggestion, String rule, String scenario, String agent) {

    /**
     * Without an agent tag: every finding written before review agents (spec §1). {@code agent} is the lens or
     * repository agent that found it (a built-in name, or a {@code .codespire.d/} agent's name); in a combined call it
     * is model text, so the agent severity cap fails closed on it.
     */
    public Finding(String path, LineRange range, Severity severity, FindingCategory category,
                   String message, String suggestion, String rule, String scenario) {
        this(path, range, severity, category, message, suggestion, rule, scenario, null);
    }

    /**
     * Without a failure scenario: every finding written before review quality increment 7a. {@code scenario} is the
     * concrete failing input or state and the wrong result it causes; a MINOR or higher finding without one is left
     * out of the review.
     */
    public Finding(String path, LineRange range, Severity severity, FindingCategory category,
                   String message, String suggestion, String rule) {
        this(path, range, severity, category, message, suggestion, rule, null);
    }

    /** The shape before {@code rule} existed: no rule cited. */
    public Finding(String path, LineRange range, Severity severity, FindingCategory category,
                   String message, String suggestion) {
        this(path, range, severity, category, message, suggestion, null);
    }

    /**
     * The shape before {@code category} existed. Kept so the thirty-odd construction sites that do
     * not care about it stay readable, and because a category is genuinely optional.
     */
    public Finding(String path, LineRange range, Severity severity, String message, String suggestion) {
        this(path, range, severity, null, message, suggestion);
    }

    /**
     * Same finding, different category.
     *
     * <p>Exists because rebuilding this record by listing its components is the trap the 2026-08-28
     * work recorded: adding a component compiles at every rebuild site, since the shorter convenience
     * constructor above stays valid, and the new field is silently dropped. A wither enumerates the
     * components once, next to the record, so there is one place to update rather than a search.
     */
    public Finding withCategory(FindingCategory replacement) {
        return new Finding(path, range, severity, replacement, message, suggestion, rule, scenario, agent);
    }

    /** Same finding, another severity: the rule severity cap lowers one (increment 4b). */
    public Finding withSeverity(Severity replacement) {
        return new Finding(path, range, replacement, category, message, suggestion, rule, scenario, agent);
    }

    /** Same finding, citing another rule file, or none. */
    public Finding withRule(String replacement) {
        return new Finding(path, range, severity, category, message, suggestion, replacement, scenario, agent);
    }

    /** The same finding with another failure scenario (7a); the other components are carried over. */
    public Finding withScenario(String replacement) {
        return new Finding(path, range, severity, category, message, suggestion, rule, replacement, agent);
    }

    /** The same finding, tagged with another agent, or none. */
    public Finding withAgent(String replacement) {
        return new Finding(path, range, severity, category, message, suggestion, rule, scenario, replacement);
    }
}
