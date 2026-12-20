package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkAcceptance;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkSteps;
import java.time.ZoneOffset;
import dev.codespire.orchestrator.operator.OperatorDirectory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The part of a pull request body that says a build was delivered without verification (ADR-046, amended
 * 2026-12-20): which build, why its checks did not run, and who accepted it with which note, or that
 * the repository has no checks and nobody was asked. A reviewer of the pull
 * request must not read an accepted build as a verified one.
 *
 * <p>The note and the name are a person's text, so each is cut to one line and neutralised as Markdown
 * ({@link UntrustedText#neutralise}): neither can mention anyone, render as HTML or start a heading.
 */
final class WorkPullRequestUnverified {
    private static final String HEADING = "**Not verified.** The check commands did not run on this build.\n\n";
    private static final String NO_CHECKS = "No check commands are set for this repository, so it went on without a decision.\n";
    /** Shown for an operator the directory has no name for; a subject is an opaque id and is never posted. */
    static final String UNNAMED = "an operator";

    /** One accepted execution; {@code step} is null on an item with no plan steps. */
    private record Accepted(Integer step, WorkExecution execution) {}

    private WorkPullRequestUnverified() {}

    /**
     * The section as delivery posts it, with each operator named as they last signed in.
     *
     * @param directory reads the operators among some subjects, once and only when a build was accepted
     */
    static String section(WorkSteps steps, WorkExecution delivered, Function<Collection<String>, List<OperatorDirectory.Operator>> directory) {
        List<String> resolvers = accepted(steps, delivered).stream().map(entry -> entry.execution().acceptance())
                .filter(acceptance -> !acceptance.byPolicy()).map(WorkAcceptance::resolver).distinct().toList();
        Map<String, String> names = new HashMap<>();
        if (resolvers.isEmpty()) return section(steps, delivered, names);
        for (OperatorDirectory.Operator operator : directory.apply(resolvers)) {
            String name = operator.displayName() == null || operator.displayName().isBlank() ? operator.username() : operator.displayName();
            if (name != null && !name.isBlank()) names.put(operator.subject(), name);
        }
        return section(steps, delivered, names);
    }

    /**
     * The section, starting with a blank line; empty when every delivered build passed its checks.
     *
     * @param steps the item's plan cursor, or null when it builds as one step
     * @param delivered the execution delivery publishes
     * @param names the display name of each resolver the directory knows
     */
    static String section(WorkSteps steps, WorkExecution delivered, Map<String, String> names) {
        List<Accepted> accepted = accepted(steps, delivered);
        if (accepted.isEmpty()) return "";
        StringBuilder out = new StringBuilder("\n\n").append(HEADING);
        for (Accepted entry : accepted) out.append(line(entry, names));
        return out.toString().stripTrailing();
    }

    private static List<Accepted> accepted(WorkSteps steps, WorkExecution delivered) {
        List<Accepted> accepted = new ArrayList<>();
        if (steps != null) {
            for (WorkSteps.StepResult step : steps.completed())
                if (step.execution().acceptance() != null) accepted.add(new Accepted(step.index() + 1, step.execution()));
            return accepted;
        }
        if (delivered != null && delivered.acceptance() != null) accepted.add(new Accepted(null, delivered));
        return accepted;
    }

    private static String line(Accepted entry, Map<String, String> names) {
        WorkAcceptance acceptance = entry.execution().acceptance();
        String build = "- " + (entry.step() == null ? "" : "Step " + entry.step() + ": ") + "`" + entry.execution().verification().reason() + "`. ";
        if (acceptance.byPolicy()) return build + NO_CHECKS;
        String name = names.get(acceptance.resolver());
        return build + "Accepted by "
                + (name == null || name.isBlank() ? UNNAMED : text(name)) + " on " + acceptance.at().atOffset(ZoneOffset.UTC).toLocalDate()
                + ": " + text(acceptance.note()) + "\n";
    }

    private static String text(String value) {
        return UntrustedText.neutralise(value, UntrustedText.Markup.MARKDOWN).replaceAll("\\s+", " ").strip();
    }
}
