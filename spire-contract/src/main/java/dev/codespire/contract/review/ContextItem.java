package dev.codespire.contract.review;

/**
 * kind: JIRA_TICKET | CONFLUENCE_PAGE | ISSUE | PULL_REQUEST | EPIC | RULE | RULE_NOT_DELIVERED | AGENT |
 * CODE_SNIPPET | MEMORY_NOTE | CI_CHECKS | CI_LOG | SCANNING_ALERT | INPUT_NOT_READ.
 */
public record ContextItem(String kind, String title, String body, String uri) {

    /**
     * The one spelling of the retrieved-source kind, shared because three modules act on it and each
     * acted on its own copy of the literal.
     *
     * <p>{@code CodeContextProvider} (spire-context-code) emits it, {@code ContextWorker}
     * (spire-review-worker) excludes it from level-2 reference mining — a {@code PROJ-123} sitting in
     * a source comment must never become a live ticket fetch — and {@code ReviewPromptBuilder}
     * (spire-llm) routes it to the dedicated {@code {{code_context}}} prompt slot rather than the
     * shared ticket budget. All three already depend on this module. With three unshared literals, a
     * rename on the emitting side silently switched off both of the other two behaviours at once, and
     * every test asserted against its own copy of the string, so nothing could fail on the break.
     */
    public static final String CODE_SNIPPET = "CODE_SNIPPET";

    /**
     * A repository rule file from the target branch ({@link RuleFile}); the title is the file's name. Shared for the
     * same reason as {@link #CODE_SNIPPET}: the rules provider emits it, and the prompt builder and the harness input
     * files route it to the rules slot, away from the linked-issue context.
     */
    public static final String RULE = "RULE";

    /**
     * A rule file that exists but was not delivered ({@link RuleFile#notDelivered}): the title is its name, the body
     * the one-line reason. It carries no rules; the review names it so a missing file is never silent.
     */
    public static final String RULE_NOT_DELIVERED = "RULE_NOT_DELIVERED";

    /**
     * A repository agent file ({@link RepoAgent}) from the target branch: the title is the file's name, the body the
     * whole file. Its body is instructions under a locked lead, so it goes into the review's system text, never into
     * the linked-issue context (review agents, spec §1).
     */
    public static final String AGENT = "AGENT";

    /**
     * The head commit's CI checks, one item: the title names the commit, the body lists each check's name and
     * conclusion (review quality increment 6a).
     */
    public static final String CI_CHECKS = "CI_CHECKS";

    /** The end of a failed check's log: the title is the check's name. Never on a fork pull request. */
    public static final String CI_LOG = "CI_LOG";

    /** One open code scanning alert on a changed file. Never on a fork pull request. */
    public static final String SCANNING_ALERT = "SCANNING_ALERT";

    /**
     * An input the review could not read (a missing permission, a failed read): the title names the input, the body
     * is the one-line note the posted summary shows. It never reaches the model.
     */
    public static final String INPUT_NOT_READ = "INPUT_NOT_READ";

    /** True for the three CI kinds the model reads, which go first in the context, in their own section. */
    public static boolean ciKind(ContextItem item) {
        return CI_CHECKS.equals(item.kind()) || CI_LOG.equals(item.kind()) || SCANNING_ALERT.equals(item.kind());
    }

    /**
     * True for both rule kinds and for a repository agent, none of which go into the linked-issue context. Static, not
     * an {@code isX()} accessor: Jackson would write that as a property of every stored item.
     */
    public static boolean ruleKind(ContextItem item) {
        return RULE.equals(item.kind()) || RULE_NOT_DELIVERED.equals(item.kind()) || AGENT.equals(item.kind());
    }
}
