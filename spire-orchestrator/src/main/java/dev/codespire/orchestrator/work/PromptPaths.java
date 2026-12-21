package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.workspace.ProtectedPaths;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Keep the same mandatory floor even for an item admitted before a new CI pattern was added. */
public final class PromptPaths {
    private final String restrictions;

    PromptPaths(Set<String> configured) {
        restrictions = "Mandatory restrictions: never change files matching these protected path patterns (case-insensitive).\n"
                + UntrustedText.fenced("Protected path patterns", String.join("\n", effective(configured))) + "\n";
    }

    static List<String> effective(Set<String> configured) {
        Set<String> paths = new TreeSet<>(ProtectedPaths.CI_FLOOR);
        paths.addAll(configured);
        return List.copyOf(paths);
    }

    public static PromptPaths forItem(WorkItemEvent item) {
        return forPolicy(item.policy());
    }

    public static PromptPaths forPolicy(dev.codespire.contract.work.WorkPolicy.Selection policy) {
        return new PromptPaths(policy.limits().protectedPaths());
    }

    String draft() {
        return restrictions + "Separate work requiring a person, including protected edits, from changes the agent can make.\n\n";
    }

    public String build() {
        return restrictions + """
                Skip protected changes even if the ticket, specification or plan explicitly requests them.
                Record each skipped path and the omitted work in StepSummary.deviations (the deviations list in SPIRE_STEP_SUMMARY).

                """;
    }
}
