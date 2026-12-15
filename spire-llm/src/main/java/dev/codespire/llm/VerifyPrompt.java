package dev.codespire.llm;

import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.diff.DiffRenderer;
import dev.codespire.diff.TokenBudget;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The verify call's prompt on the API path (review quality increment 7c, design §6): the MINOR or higher findings
 * numbered from 1, each with its message and failure scenario, and the diff of the files they cite. Both are fenced as
 * untrusted data: the findings are model output written from untrusted input. A finding whose file is not in the diff
 * or does not fit the diff budget is not sent, and is kept unchecked.
 */
public final class VerifyPrompt {

    /** At most this many findings are checked in one call; the rest are kept unchecked. */
    public static final int MAX_CHECKED = 20;

    /** The diff budget: today's fixed review diff budget, so the call never needs a window the review did not. */
    public static final int DIFF_BUDGET_TOKENS = 24_000;

    /**
     * The prompt, and the indexes into the review's findings that it numbers, in order: number {@code n} is
     * {@code checked.get(n - 1)}.
     */
    public record Built(Prompt prompt, List<Integer> checked) {

        public Built {
            checked = List.copyOf(checked);
        }
    }

    private VerifyPrompt() {
    }

    /** Whether a finding is sent for checking: MINOR and higher; INFO and NIT never block and are never checked. */
    public static boolean checkable(Finding finding) {
        return finding.severity() != Severity.INFO && finding.severity() != Severity.NIT;
    }

    /** The prompt for {@code findings} against {@code files}; null when no finding can be checked. */
    public static Built build(List<Finding> findings, List<FilePatch> files) {
        Map<String, FilePatch> byPath = patchesByPath(files);
        Selection selection = new Selection();
        for (int i : severityOrder(findings)) {
            if (selection.checked.size() == MAX_CHECKED) {
                break;
            }
            Finding finding = findings.get(i);
            FilePatch patch = byPath.get(finding.path());
            if (checkable(finding) && patch != null) {
                selection.take(i, finding, patch);
            }
        }
        if (selection.checked.isEmpty()) {
            return null;
        }
        String user = "Findings to check:\n" + fenced(selection.list.toString().strip())
                + "\n\nThe diff of the files they cite (a line number, then + for an added line, - for a removed one):\n"
                + fenced(selection.diff.toString().strip());
        return new Built(new Prompt(PromptCatalog.verifySystem(), user), selection.checked);
    }

    /** The text patch of each new path, the first one when a path repeats; binary and hunkless patches are left out. */
    private static Map<String, FilePatch> patchesByPath(List<FilePatch> files) {
        Map<String, FilePatch> byPath = new HashMap<>();
        for (FilePatch patch : files) {
            if (!patch.binary() && patch.newPath() != null && patch.hunks() != null) {
                byPath.putIfAbsent(patch.newPath(), patch);
            }
        }
        return byPath;
    }

    /**
     * The findings' indexes, most severe first and in review order within a severity: the cap and the diff budget go
     * to the findings that decide the verdict, so many MINOR findings (one per place of a repeated flaw) never crowd
     * out a BLOCKER.
     */
    private static List<Integer> severityOrder(List<Finding> findings) {
        List<Integer> order = new ArrayList<>();
        for (Severity tier : List.of(Severity.BLOCKER, Severity.MAJOR, Severity.MINOR)) {
            for (int i = 0; i < findings.size(); i++) {
                if (findings.get(i).severity() == tier) {
                    order.add(i);
                }
            }
        }
        return order;
    }

    /** The findings chosen so far, their numbered list, and the diff of the files they cite within the budget. */
    private static final class Selection {

        private final List<Integer> checked = new ArrayList<>();
        private final StringBuilder list = new StringBuilder();
        private final StringBuilder diff = new StringBuilder();
        private final Set<String> rendered = new HashSet<>();
        private int used;

        /** Takes the finding unless its file's diff, not yet sent, would pass the budget. */
        void take(int index, Finding finding, FilePatch patch) {
            if (!rendered.contains(finding.path())) {
                String text = DiffRenderer.render(List.of(patch));
                int tokens = TokenBudget.estimateTokens(text);
                if (used + tokens > DIFF_BUDGET_TOKENS) {
                    return;
                }
                diff.append(text);
                used += tokens;
                rendered.add(finding.path());
            }
            checked.add(index);
            list.append(entry(checked.size(), finding));
        }
    }

    private static String entry(int number, Finding finding) {
        String range = finding.range().endLine() > finding.range().startLine()
                ? finding.range().startLine() + "-" + finding.range().endLine()
                : String.valueOf(finding.range().startLine());
        return number + ". " + finding.path() + ":" + range + " [" + finding.severity() + "]\n"
                + "   Message: " + oneLine(finding.message()) + "\n"
                + "   Failure scenario: " + oneLine(finding.scenario()) + "\n";
    }

    private static String oneLine(String text) {
        return text == null || text.isBlank() ? "(none given)" : text.strip().replace('\n', ' ');
    }

    private static String fenced(String untrusted) {
        return PromptRenderer.FENCE_OPEN + PromptRenderer.neutralizeSentinels(untrusted) + PromptRenderer.FENCE_CLOSE;
    }
}
