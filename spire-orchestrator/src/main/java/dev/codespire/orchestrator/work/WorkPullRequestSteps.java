package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkSteps;
import java.util.ArrayList;
import java.util.List;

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
    private static final String CUT = "\n_Details cut to fit. See the dashboard for the full plan and summaries._\n";

    /** One step as the body lists it; {@code summary} is null when its run recorded none. */
    record Line(String title, boolean empty, StepSummary summary) {}

    private WorkPullRequestSteps() {}

    /**
     * The lines of a finished cursor: each completed step with its plan title and its newest summary.
     *
     * @param titles the plan's steps in order; a missing one falls back to the step's number
     */
    static List<Line> lines(WorkSteps steps, List<WorkArtifacts.Step> titles, List<WorkStepSummaries.Step> summaries) {
        List<Line> lines = new ArrayList<>();
        for (WorkSteps.StepResult step : steps.completed()) {
            int index = step.index();
            String title = titles != null && index < titles.size() ? titles.get(index).title() : "Step " + (index + 1);
            StepSummary summary = summaries.stream().filter(written -> written.stepIndex() == index).findFirst()
                    .map(WorkStepSummaries.Step::summary).orElse(null);
            lines.add(new Line(title, step.empty(), summary));
        }
        return lines;
    }

    static String section(WorkItemEvent item, WorkArtifacts.Evidence plan, List<WorkStepSummaries.Step> summaries) {
        if (item.steps() != null)
            return "\n\n" + section(lines(item.steps(), plan.steps(), summaries), plan.operatorActions());
        return summaries.stream().filter(step -> step.runId().equals(item.progress().execution().runId()))
                .map(WorkStepSummaries.Step::summary).filter(summary -> summary != null && !summary.deviations().isEmpty())
                .map(summary -> "\n\n**Build deviations**\n\n- " + String.join("\n- ", summary.deviations().stream()
                        .map(WorkPullRequestSteps::text).toList())).findFirst().orElse("");
    }

    static String section(List<Line> lines) {
        return section(lines, List.of());
    }

    static String section(List<Line> lines, List<String> actions) {
        StringBuilder out = new StringBuilder("**Plan steps:**\n\n");
        List<String> titles = titles(lines);
        int available = MAX_CHARS - out.length() - CUT.length() - titles.stream().mapToInt(String::length).sum();
        String manual = actions(actions, available);
        available -= manual.length();
        List<String> deviations = new ArrayList<>();
        boolean cut = false;
        for (Line line : lines) {
            String omissions = deviations(line.summary());
            if (omissions.length() > available) {
                omissions = "";
                cut = true;
            }
            deviations.add(omissions);
            available -= omissions.length();
        }
        for (int n = 0; n < lines.size(); n++) {
            out.append(titles.get(n)).append(deviations.get(n));
            String details = details(lines.get(n).summary());
            if (details.length() > available) cut = true;
            else {
                out.append(details);
                available -= details.length();
            }
        }
        return out.append(manual).append(cut && !manual.endsWith(CUT) ? CUT : "").toString();
    }

    private static List<String> titles(List<Line> lines) {
        List<String> titles = new ArrayList<>();
        for (Line line : lines)
            titles.add((titles.size() + 1) + ". " + text(line.title()) + (line.empty() ? " (empty)" : "") + "\n");
        return titles;
    }

    private static String actions(List<String> actions, int available) {
        if (actions.isEmpty()) return "";
        StringBuilder manual = new StringBuilder("\n**Outstanding operator actions**\n\n");
        for (String action : actions) {
            String bullet = "- " + text(action) + "\n";
            if (manual.length() + bullet.length() > available) return manual.append(CUT).toString();
            manual.append(bullet);
        }
        return manual.toString();
    }

    private static String deviations(StepSummary summary) {
        StringBuilder out = new StringBuilder();
        if (summary != null) items(out, "Deviated from the plan", summary.deviations());
        return out.toString();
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

    /** One neutralised line: a newline would let agent text start a heading or leave the list. */
    private static String text(String value) {
        String line = UntrustedText.neutralise(value == null ? "" : value, UntrustedText.Markup.MARKDOWN).replaceAll("\\s+", " ").strip();
        line = line.replace("[", "&#91;").replace("](", "]\u200B(");
        if (line.length() <= StepSummary.MAX_ITEM_CHARS) return line;
        int end = StepSummary.MAX_ITEM_CHARS;
        if (Character.isHighSurrogate(line.charAt(end - 1))) end--;
        return line.substring(0, end) + "…";
    }
}
