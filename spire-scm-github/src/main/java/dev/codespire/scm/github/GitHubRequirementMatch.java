package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.codespire.scm.github.GitHubRequiredContexts.Required;

import java.util.ArrayList;
import java.util.List;

/**
 * Which of a branch's required checks ({@link GitHubRequiredContexts}) the head's reported checks meet, for the
 * rollup read ({@link GitHubRollupChecks}) and its REST fallback ({@link GitHubReviewFallback}) alike
 * (artyomsv/code-spire#627).
 */
final class GitHubRequirementMatch {

    /**
     * One reported check: its name, the app that reported it ({@code null} for a commit status, which names none), and
     * whether GitHub marked it required for the pull request.
     */
    record Reported(String name, Long app, boolean flagged) {
    }

    private GitHubRequirementMatch() {
    }

    /**
     * A check meets a requirement with its name, from the pinned app when there is one. A check run is matched by its
     * app alone: GitHub's flag says the name is required, not which of two pins on that name it meets. A commit status
     * names no app, so GitHub's flag is the only evidence that it meets a pinned requirement.
     */
    static boolean meets(Reported check, Required requirement) {
        if (!requirement.context().equals(check.name())) return false;
        if (requirement.appId() == null) return true;
        return check.app() == null ? check.flagged() : requirement.appId().equals(check.app());
    }

    /** The requirements no reported check meets, each name-and-app pair once. */
    static List<Required> unmet(List<Required> requirements, List<Reported> reported) {
        reported.forEach(check -> requireOnePin(check, requirements));
        return requirements.stream().filter(r -> reported.stream().noneMatch(check -> meets(check, r))).toList();
    }

    /**
     * One label per unmet requirement: its name, with the pinned app when another unmet requirement has the same name,
     * so two pins on one name count and read as two. A line break in a name is a space: a label is one line.
     */
    static List<String> labels(List<Required> unmet) {
        List<String> labels = new ArrayList<>();
        for (Required requirement : unmet) {
            boolean repeated = unmet.stream().filter(r -> r.context().equals(requirement.context())).count() > 1;
            String name = requirement.context().replaceAll("\\R", " ");
            labels.add(repeated ? name + " (" + appName(requirement) + ")" : name);
        }
        return List.copyOf(labels);
    }

    /**
     * A flagged commit status meets a pin on its name only through GitHub's flag, which says the name is required and
     * not which requirement it meets: when its name has a pin and any second requirement, another pin or one from any
     * app, nothing tells whether the pinned app reported, so the read is unreadable (review of PR
     * artyomsv/code-spire#630).
     */
    private static void requireOnePin(Reported check, List<Required> requirements) {
        if (check.app() != null || !check.flagged()) return;
        long onName = requirements.stream().filter(r -> r.context().equals(check.name())).distinct().count();
        if (pinsOn(check.name(), requirements) > 0 && onName > 1) {
            throw new GitHubRequiredContexts.Unreadable("A commit status cannot show which pinned app posted it");
        }
    }

    /** How many requirements pin an app to {@code name}. */
    static long pinsOn(String name, List<Required> requirements) {
        return requirements.stream().filter(r -> r.appId() != null && r.context().equals(name)).distinct().count();
    }

    /** Adds each label as a pending commit status, in the REST shape {@link GitHubCheckReduction} reads. */
    static void addPending(ArrayNode statuses, List<String> labels) {
        labels.forEach(label -> statuses.add(JsonNodeFactory.instance.objectNode().put("context", label)
                .put("state", "pending")));
    }

    private static String appName(Required requirement) {
        return requirement.appId() == null ? "any app" : "app " + requirement.appId();
    }
}
