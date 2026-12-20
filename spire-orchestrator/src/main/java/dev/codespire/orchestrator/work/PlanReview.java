package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.workspace.PathGlob;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Advisory findings for the decision, separate from structural validation and the push gate. */
public record PlanReview(int executableSteps, long remainingBuildRuns, boolean noRetry, List<Finding> findings) {
    /** One-based position in the executable list, as numbered on the ticket and dashboard. */
    public record Finding(int step, String path) {}

    private static final Pattern TOKEN = Pattern.compile("[^\\s`'\"<>(),:;!?\\[\\]{}=“”‘’|—–]+");
    private static final Pattern CODE = Pattern.compile("(?<!`)`+([^`\\r\\n]+)`+");

    static PlanReview inspect(WorkItemEvent item, List<WorkArtifacts.Step> steps) {
        return inspect(steps, item.policy().limits(), item.progress().runs());
    }

    static PlanReview inspect(List<WorkArtifacts.Step> steps, WorkPolicyLimits limits, long spent) {
        List<PathGlob> globs = PathGlob.compileAll(PromptPaths.effective(limits.protectedPaths()));
        Set<Finding> findings = new LinkedHashSet<>();
        for (int i = 0; i < steps.size(); i++) {
            WorkArtifacts.Step step = steps.get(i);
            for (String field : List.of(step.title(), step.instruction(), step.doneWhen())) {
                var code = CODE.matcher(field);
                int from = 0;
                while (code.find()) {
                    prose(field.substring(from, code.start()), i + 1, globs, findings);
                    // Try a quoted filename intact before splitting a command or punctuated list.
                    String span = code.group(1).strip();
                    if (!check(span, i + 1, globs, findings) || span.contains(" "))
                        prose(span, i + 1, globs, findings);
                    from = code.end();
                }
                prose(field.substring(from), i + 1, globs, findings);
            }
        }
        long remaining = Math.max(0, limits.maxRunsPerItem() - spent);
        return new PlanReview(steps.size(), remaining, remaining == steps.size(), List.copyOf(findings));
    }

    private static void prose(String text, int step, List<PathGlob> globs, Set<Finding> findings) {
        var tokens = TOKEN.matcher(text);
        while (tokens.find()) {
            int start = tokens.start(), end = tokens.end();
            while (start < end && text.charAt(start) == '*') start++;
            while (end > start && ".*".indexOf(text.charAt(end - 1)) >= 0) end--;
            check(text.substring(start, end), step, globs, findings);
        }
    }

    private static boolean check(String path, int step, List<PathGlob> globs, Set<Finding> findings) {
        path = path.replace('\\', '/');
        if (path.startsWith("./")) path = path.substring(2);
        if (path.isEmpty()) return false;
        for (PathGlob glob : globs) {
            if (glob.matches(path)) {
                findings.add(new Finding(step, path));
                return true;
            }
        }
        return false;
    }
}
