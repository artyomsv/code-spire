package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkSteps;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The steps section of a plan's pull request body (M4 slice 3, §6.6, A13): each step's number and title, "empty" where it
 * changed nothing, and the decisions, rejected alternatives and deviations its agent recorded.
 *
 * <p>The titles come from the plan and the summaries from the agent, so both are untrusted: each value is cut to one
 * line and neutralised as Markdown outside a fence ({@link UntrustedText#neutralise}), so it can neither mention anyone
 * nor render as HTML, and no value can start a heading or end the list. The whole section is capped well under the
 * forge's body limit: every title is kept, and summaries stop with a note once the cap is near.
 */
final class WorkPullRequestSteps {
    /** GitHub refuses a body over 65,536 characters; the rest of the body is a few lines. */
    static final int MAX_CHARS = 32_000;
    private static final int BULLET_SPACE = StepSummary.MAX_ITEM_CHARS + 50;
    private static final String HEADING = "**Completed plan steps**\n\n";
    private static final String ACTIONS = "\n**Outstanding operator actions**\n\n";
    /** GitHub links {@code www.example.com} with no scheme, where it starts a word: not inside a path. */
    private static final Pattern BARE_WWW = Pattern.compile("(?i)(^|[\\s*_~(])(www)\\.");
    private static final String CUT = "\n_Details cut to fit. See the dashboard for the full plan and summaries._\n";

    /** One step as the body lists it; {@code summary} is null when its run recorded none. */
    record Line(String title, boolean empty, StepSummary summary) {}

    private WorkPullRequestSteps() {}

    /**
     * Each completed step with its approved title and its accepted run’s summary.
     *
     * @param titles the plan's steps in order; a missing one falls back to the step's number
     */
    static List<Line> lines(WorkSteps steps, List<WorkArtifacts.Step> titles, List<WorkStepSummaries.Step> summaries) {
        List<Line> lines = new ArrayList<>();
        for (WorkSteps.StepResult step : steps.completed()) {
            int index = step.index();
            String title = titles != null && index < titles.size() ? titles.get(index).title() : "Step " + (index + 1);
            StepSummary summary = summaries.stream().filter(written -> written.stepIndex() == index && written.runId().equals(step.execution().runId())).findFirst()
                    .map(WorkStepSummaries.Step::summary).orElse(null);
            lines.add(new Line(title, step.empty(), summary));
        }
        return lines;
    }

    static String section(WorkItemEvent item, WorkArtifacts.Evidence plan, List<WorkStepSummaries.Step> summaries) {
        if (item.steps() != null) {
            // A successful retry can still carry an old refusal gate. Only an unfinished cursor omits work.
            WorkGate.Refusal refusal = item.steps().done() ? null : item.gate().refusal();
            return "\n\n" + section(lines(item.steps(), plan.steps(), summaries), plan.operatorActions(), refusal, plan.steps());
        }
        return summaries.stream().filter(step -> step.runId().equals(item.progress().execution().runId()))
                .map(WorkStepSummaries.Step::summary).filter(summary -> summary != null && !summary.deviations().isEmpty())
                .map(summary -> "\n\n**Build deviations**\n\n- " + String.join("\n- ", summary.deviations().stream()
                        .map(WorkPullRequestSteps::text).toList())).findFirst().orElse("");
    }

    static String section(List<Line> lines) {
        return section(lines, List.of());
    }

    static String section(List<Line> lines, List<String> actions) {
        return section(lines, actions, null, List.of());
    }

    static String section(List<Line> lines, List<String> actions, WorkGate.Refusal refusal, List<WorkArtifacts.Step> plan) {
        List<String> titles = new ArrayList<>();
        for (Line line : lines)
            titles.add((titles.size() + 1) + ". " + text(line.title()) + (line.empty() ? " (empty)" : "") + "\n");
        StringBuilder omitted = omissions(refusal, plan);
        // Keep every title. Reserve room for each kind of omission before ordinary decisions and alternatives.
        Budget budget = new Budget(MAX_CHARS - 2 - HEADING.length() - CUT.length() - omitted.length()
                - titles.stream().mapToInt(String::length).sum());
        int deviationReserve = lines.stream().anyMatch(line -> line.summary() != null && !line.summary().deviations().isEmpty())
                ? BULLET_SPACE : 0;
        if (refusal != null) {
            int reserve = deviationReserve + (actions.isEmpty() ? 0 : ACTIONS.length() + BULLET_SPACE);
            for (var change : refusal.blocked())
                if (!budget.take(omitted, "- " + inline(change.kind()) + " " + inline(change.path()) + "\n", reserve)) break;
        }
        if (!actions.isEmpty()) {
            budget.spend(omitted, ACTIONS);
            for (String action : actions)
                if (!budget.take(omitted, "- " + inline(action) + "\n", deviationReserve)) break;
        }
        List<StringBuilder> deviations = deviations(lines, budget);
        StringBuilder out = new StringBuilder(HEADING);
        for (int n = 0; n < lines.size(); n++) {
            out.append(titles.get(n)).append(deviations.get(n));
            budget.take(out, details(lines.get(n).summary()), 0);
        }
        return out.append(omitted).append(budget.cut ? CUT : "").toString();
    }

    /** The refused step, the steps never built, and the heading the blocked paths go under; empty without a refusal. */
    private static StringBuilder omissions(WorkGate.Refusal refusal, List<WorkArtifacts.Step> plan) {
        StringBuilder omitted = new StringBuilder();
        if (refusal == null) return omitted;
        int step = refusal.step();
        omitted.append("\n**Refused step ").append(step).append("** — ").append(text(plan.get(step - 1).title())).append('\n');
        if (step < plan.size()) omitted.append("\n**Unbuilt steps**\n\n");
        for (int i = step; i < plan.size(); i++)
            omitted.append(i + 1).append(". ").append(text(plan.get(i).title())).append('\n');
        return omitted.append("\n**Blocked changes in step ").append(step).append("**\n\n");
    }

    /** Each step's deviations, which go before ordinary decisions: what a build did not do is what a reviewer needs. */
    private static List<StringBuilder> deviations(List<Line> lines, Budget budget) {
        List<StringBuilder> deviations = new ArrayList<>();
        for (Line line : lines) {
            StringBuilder included = new StringBuilder();
            deviations.add(included);
            if (line.summary() == null) continue;
            for (String deviation : line.summary().deviations())
                if (!budget.take(included, "   - Deviated from the plan: " + text(deviation) + "\n", 0)) break;
        }
        return deviations;
    }

    /** What is left of the section's cap, and whether anything was left out for it. */
    private static final class Budget {
        private int available;
        private boolean cut;

        Budget(int available) { this.available = available; }

        /** Appends {@code text} when it fits and leaves {@code reserve}; otherwise marks the section cut. */
        boolean take(StringBuilder out, String text, int reserve) {
            if (text.length() > available - reserve) {
                cut = true;
                return false;
            }
            spend(out, text);
            return true;
        }

        void spend(StringBuilder out, String text) {
            out.append(text);
            available -= text.length();
        }
    }

    private static String details(StepSummary summary) {
        if (summary == null) return "   - No decisions recorded\n";
        StringBuilder out = new StringBuilder();
        items(out, "Decided", summary.decisions());
        items(out, "Rejected", summary.alternativesRejected());
        return out.isEmpty() && summary.deviations().isEmpty() ? "   - No decisions recorded\n" : out.toString();
    }

    private static void items(StringBuilder out, String label, List<String> values) {
        for (String value : values) out.append("   - ").append(label).append(": ").append(text(value)).append('\n');
    }

    /** One neutralised line, cut to a summary item's length: a newline would let agent text start a heading or leave the list. */
    private static String text(String value) {
        String line = inline(value);
        if (line.length() <= StepSummary.MAX_ITEM_CHARS) return line;
        int end = StepSummary.MAX_ITEM_CHARS;
        if (Character.isHighSurrogate(line.charAt(end - 1))) end--;
        return line.substring(0, end) + "…";
    }

    /**
     * One neutralised line, whole: a blocked path or an operator action is cut only by the section's budget. A link the
     * forge would make from a bare address is broken with a zero-width space, so the factory's pull request offers no
     * destination an agent or a ticket wrote.
     */
    private static String inline(String value) {
        String line = UntrustedText.neutralise(value == null ? "" : value, UntrustedText.Markup.MARKDOWN).replaceAll("\\s+", " ").strip();
        line = line.replace("[", "&#91;").replace("](", "]\u200B(").replace("://", ":\u200B//");
        return BARE_WWW.matcher(line).replaceAll("$1$2\u200B.");
    }
}
