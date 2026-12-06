package dev.codespire.llm;

import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.llm.TemplateWithAdditions;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.FilePatch;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the review prompt. Prompt-injection posture (SECURITY.md):
 * ALL PR text, diff content, and retrieved context is fenced as UNTRUSTED
 * DATA; the system message is never assembled from untrusted content and
 * explicitly instructs the model to ignore instructions inside the data.
 */
public final class ReviewPromptBuilder {

    private ReviewPromptBuilder() {
    }

    /**
     * What a review is built from.
     *
     * @param alreadyReported the prior findings still open, which the model is told not to raise again
     */
    public record ReviewInput(PullRequest pr, List<FilePatch> patches, List<ContextItem> context,
                              List<PriorFinding> alreadyReported) {
    }

    /**
     * How a review prompt is rendered: the REVIEW template with the repository's lens additions, and the model's
     * limits the diff is sized to.
     */
    public record Setup(TemplateWithAdditions review, DiffBudget.Limits limits) {
    }

    /**
     * The built prompt and what was cut to fit it.
     *
     * @param omittedFiles  the changed files the model will not fully see; empty when the whole diff went in
     * @param clippedInputs the fenced inputs cut to their budget ({@code diff} whenever a file was omitted)
     * @param size          whether more diff was sent than today's fixed budget allowed, so a timeout must not re-send it
     * @param rules         what the review must say about the repository's rule files, and which sent ones block
     * @param inputNotes    one Markdown line per input that could not be read (CI checks, a log, scanning alerts)
     */
    public record Built(Prompt prompt, List<String> omittedFiles, Set<String> clippedInputs, PromptSize size,
                        Rules rules, List<String> inputNotes) {

        public Built {
            omittedFiles = List.copyOf(omittedFiles);
            clippedInputs = Collections.unmodifiableSet(new LinkedHashSet<>(clippedInputs));
            rules = rules == null ? Rules.NONE : rules;
            inputNotes = inputNotes == null ? List.of() : List.copyOf(inputNotes);
        }

        /** Without input notes: every input was read, or none was asked for. */
        public Built(Prompt prompt, List<String> omittedFiles, Set<String> clippedInputs, PromptSize size,
                     Rules rules) {
            this(prompt, omittedFiles, clippedInputs, size, rules, List.of());
        }

        /** Without rule files to name or to grade by: a review of a repository with no rules. */
        public Built(Prompt prompt, List<String> omittedFiles, Set<String> clippedInputs, PromptSize size) {
            this(prompt, omittedFiles, clippedInputs, size, Rules.NONE);
        }

        /** The rule notes for the summary (increment 4a). */
        public List<String> ruleNotes() {
            return rules.notes();
        }

        /** The repository agents in the prompt and whether each is blocking, for the agent severity cap. */
        public Map<String, Boolean> agents() {
            return rules.agents();
        }

        /** The sent rule files that are blocking, for the severity cap (increment 4b). */
        public Set<String> blockingRules() {
            return rules.blocking();
        }

        /** Whether any fenced input was clipped (the diff, the context, the prior findings). */
        public boolean truncated() {
            return !clippedInputs.isEmpty();
        }
    }

    /**
     * The repository rule files' outcome for one prompt.
     *
     * @param notes    one Markdown line per file not sent, not delivered, or with an unreadable header, then the
     *                 repository agents' lines (review agents, spec §1)
     * @param blocking the names of the sent files whose header is {@code blocking: true}
     * @param agents   the repository agents in the prompt, each with whether it is blocking; empty when none
     */
    public record Rules(List<String> notes, Set<String> blocking, Map<String, Boolean> agents) {

        public static final Rules NONE = new Rules(List.of(), Set.of());

        public Rules {
            notes = notes == null ? List.of() : List.copyOf(notes);
            blocking = blocking == null ? Set.of() : Set.copyOf(blocking);
            agents = agents == null ? Map.of() : Collections.unmodifiableMap(new java.util.LinkedHashMap<>(agents));
        }

        /** Without repository agents. */
        public Rules(List<String> notes, Set<String> blocking) {
            this(notes, blocking, Map.of());
        }
    }

    public static Built build(PullRequest pr, List<FilePatch> patches, List<ContextItem> context) {
        return build(pr, patches, context, List.of(), null);
    }

    public static Built build(PullRequest pr, List<FilePatch> patches, List<ContextItem> context,
                              List<PriorFinding> alreadyReported) {
        return build(pr, patches, context, alreadyReported, null);
    }

    public static Built build(PullRequest pr, List<FilePatch> patches, List<ContextItem> context,
                              List<PriorFinding> alreadyReported, PromptTemplate template) {
        return build(new ReviewInput(pr, patches, context, alreadyReported), template, DiffBudget.Limits.UNKNOWN);
    }

    /**
     * The review prompt with the diff sized to the model ({@link DiffBudget}) and cut at file boundaries
     * ({@link DiffSelection}).
     *
     * @param template the operator's REVIEW template, or null for the built-in default
     * @throws DiffBudget.NoRoomForDiff when the model's window cannot hold a diff beside the rest of the prompt
     */
    public static Built build(ReviewInput input, PromptTemplate template, DiffBudget.Limits limits) {
        return buildWithAdditions(input, review(template, LensAdditions.NONE), limits);
    }

    /** The REVIEW template to render (the operator's, or the default when null) with the repository's additions. */
    public static TemplateWithAdditions review(PromptTemplate template, LensAdditions additions) {
        return new TemplateWithAdditions(
                template != null ? template : PromptCatalog.defaultTemplate(PromptKind.REVIEW), additions);
    }

    /** The same as {@link #build(ReviewInput, PromptTemplate, DiffBudget.Limits)}, with lens additions (2b). */
    public static Built buildWithAdditions(ReviewInput input, TemplateWithAdditions review, DiffBudget.Limits limits) {
        Map<String, String> values = backgroundValues(input);
        Map<String, Integer> background = InputBudgets.forWindow(PromptKind.REVIEW, limits);
        // Fitted here, whole files only, so the renderer never clips a rule mid-file (increment 4a).
        RuleSelection rules = RuleSelection.byFile(input.context(),
                InputBudgets.budgetFor(PromptKind.REVIEW, ReviewResult.RULES_INPUT, background));
        values.put(ReviewResult.RULES_INPUT, rules.text());
        // The repository agents go into the locked system text, under their lead (review agents, spec §1).
        AgentSelection agents = AgentSelection.of(input.context());
        TemplateWithAdditions withAgents = agents.prompts().isEmpty() ? review : review.withAgents(agents.prompts());
        int budget = DiffBudget.forTemplate(withAgents, values, limits);
        DiffSelection selection = DiffSelection.byFile(input.patches(), budget);
        values.put(DiffBudget.DIFF, selection.text());
        PromptRenderer.Rendered rendered = PromptRenderer.render(withAgents, values,
                InputBudgets.withDiff(background, budget));
        Set<String> clipped = clippedInputs(rendered, selection, rules);
        return new Built(rendered.prompt(), selection.omittedFiles(), clipped,
                DiffBudget.sizeOf(selection.text(), budget, PromptKind.REVIEW),
                new Rules(concat(rules.notes(), agents.notes()),
                        RuleSelection.blockingAmong(input.context(), rules.delivered()), agents.blocking()),
                inputNotes(input.context()));
    }

    /**
     * The combined call of a review whose other agents run separately (review agents, increment 2): today's prompt
     * with the lenses limited to {@link AgentPlan#combinedBuiltIns()} and the repository agents to
     * {@link AgentPlan#combinedRepoAgents()}. With every agent in the combined group it is
     * {@link #buildWithAdditions}, byte for byte.
     */
    public static Built buildCombined(ReviewInput input, AgentPlan plan, Setup setup) {
        List<ContextItem> context = input.context().stream()
                .filter(item -> !ContextItem.AGENT.equals(item.kind()) || inCombinedGroup(item, plan)).toList();
        TemplateWithAdditions review = setup.review().withLenses(Set.copyOf(plan.combinedBuiltIns()));
        return buildWithAdditions(new ReviewInput(input.pr(), input.patches(), context, input.alreadyReported()),
                review, setup.limits());
    }

    /** An agent item the combined group runs; one that cannot be read is left for {@link AgentSelection} to skip. */
    private static boolean inCombinedGroup(ContextItem item, AgentPlan plan) {
        RepoAgent agent = RepoAgent.parse(item.title(), item.body());
        return agent.malformed() != null || plan.combinedRepoAgents().contains(agent.name());
    }

    /** The inputs cut to fit: the renderer's clipped variables, the diff when a file was left out, the rules if cut. */
    static Set<String> clippedInputs(PromptRenderer.Rendered rendered, DiffSelection selection, RuleSelection rules) {
        Set<String> clipped = new LinkedHashSet<>(rendered.clippedVariables());
        if (!selection.omittedFiles().isEmpty()) {
            clipped.add(DiffBudget.DIFF);
        }
        if (rules.cut()) {
            clipped.add(ReviewResult.RULES_INPUT);
        }
        return clipped;
    }

    /** The pull request's text, the context, the code context and the prior findings, before rules and diff. */
    static Map<String, String> backgroundValues(ReviewInput input) {
        PullRequest pr = input.pr();
        Map<String, String> values = new HashMap<>();
        values.put("pr_title", pr.title() == null ? "" : pr.title());
        values.put("pr_description", pr.description() == null ? "" : pr.description());
        // The CI state goes first: the context is cut from its end, and a failed check is the stronger lead (6a).
        values.put("context", renderCi(input.context()) + renderContext(input.context(), false));
        values.put("code_context", renderContext(input.context(), true));
        values.put("prior_findings", renderAlreadyReported(input.alreadyReported()));
        return values;
    }

    private static List<String> concat(List<String> first, List<String> second) {
        List<String> all = new java.util.ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    /** The notes on inputs not read (6a), in order: built by the worker, never shown to the model. */
    public static List<String> inputNotes(List<ContextItem> context) {
        return context.stream().filter(item -> ContextItem.INPUT_NOT_READ.equals(item.kind()))
                .map(ContextItem::body).toList();
    }

    /**
     * The head commit's CI checks, then each failed check's log tail, then the code scanning alerts on the changed
     * files (review quality increment 6a): each a {@code - [KIND] title:} line, then its body on the lines below.
     */
    static String renderCi(List<ContextItem> context) {
        StringBuilder out = new StringBuilder();
        for (String kind : List.of(ContextItem.CI_CHECKS, ContextItem.CI_LOG, ContextItem.SCANNING_ALERT)) {
            for (ContextItem item : context) {
                if (kind.equals(item.kind())) {
                    out.append("- [").append(item.kind()).append("] ").append(item.title())
                            .append(":\n").append(item.body()).append('\n');
                }
            }
        }
        return out.toString();
    }

    /**
     * Partitions retrieved context by kind: {@code CODE_SNIPPET} items render into their own
     * {@code {{code_context}}} slot (its own token budget) so a chatty linked ticket in
     * {@code {{context}}} can never squeeze retrieved code definitions out by sharing one budget.
     */
    static String renderContext(List<ContextItem> context, boolean codeSnippets) {
        StringBuilder out = new StringBuilder();
        for (ContextItem item : context) {
            if (ContextItem.ruleKind(item)) {
                continue; // the rules have their own slot, {{rules}}, and their own budget (increment 4a)
            }
            if (ContextItem.ciKind(item) || ContextItem.INPUT_NOT_READ.equals(item.kind())) {
                continue; // the CI state goes first through renderCi; a note is for the summary only (6a)
            }
            boolean isCodeSnippet = ContextItem.CODE_SNIPPET.equals(item.kind());
            if (isCodeSnippet != codeSnippets) {
                continue;
            }
            out.append("- [").append(item.kind()).append("] ").append(item.title())
                    .append(": ").append(item.body()).append('\n');
        }
        return out.toString();
    }

    private static String renderAlreadyReported(List<PriorFinding> alreadyReported) {
        if (alreadyReported.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (PriorFinding finding : alreadyReported) {
            out.append("- ").append(finding.path()).append(':').append(finding.line())
                    .append(" — ").append(finding.message()).append('\n');
        }
        return out.toString();
    }
}
