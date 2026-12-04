package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.review.RuleFileHeader;
import dev.codespire.diff.TokenBudget;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The repository's rule files for one prompt, fitted to the rules budget at file boundaries (review quality increment
 * 4a, design §2). A file is sent whole or not at all, in the order the diff worker chose (blocking files, then
 * {@code .codespire}, then the rest), so a cut never leaves half a rule; every file not sent is named.
 *
 * @param text      the files as {@code ### <name>} sections, already within the budget (the renderer then has
 *                  nothing to clip)
 * @param notes     one Markdown line per rule file the review should name: not sent (budget), not delivered (a fetch
 *                  limit), or a header that could not be read
 * @param cut       true when a file was left out for the budget, which marks the review's rules input as cut
 * @param delivered the names of the files sent, in order
 */
public record RuleSelection(String text, List<String> notes, boolean cut, List<String> delivered) {

    public RuleSelection {
        notes = List.copyOf(notes);
        delivered = List.copyOf(delivered);
    }

    /** No rules: nothing to send and nothing to say. */
    public static final RuleSelection NONE = new RuleSelection("", List.of(), false, List.of());

    /**
     * @param context      the review's context items; only the rule kinds are read
     * @param budgetTokens the rules budget; 0 or less sends every file
     */
    public static RuleSelection byFile(List<ContextItem> context, int budgetTokens) {
        StringBuilder text = new StringBuilder();
        List<String> notes = new ArrayList<>();
        List<String> delivered = new ArrayList<>();
        boolean cut = false;
        for (ContextItem item : context) {
            if (ContextItem.RULE_NOT_DELIVERED.equals(item.kind())) {
                notes.add(code(item.title()) + " was " + item.body() + ".");
                continue;
            }
            if (!ContextItem.RULE.equals(item.kind())) {
                continue;
            }
            String section = (text.isEmpty() ? "" : "\n\n") + "### " + item.title() + "\n" + item.body().strip();
            if (budgetTokens > 0 && TokenBudget.estimateTokens(text + section) > budgetTokens) {
                notes.add(code(item.title()) + " was not sent: the rules budget for this review was full.");
                cut = true;
                continue;
            }
            text.append(section);
            delivered.add(item.title());
            RuleFileHeader header = RuleFile.MAIN.equals(item.title()) ? RuleFileHeader.NONE
                    : RuleFileHeader.parse(item.body());
            if (header.malformed() != null) {
                notes.add(code(item.title()) + " has a header that could not be read (" + header.malformed()
                        + "), so it was applied to every change and is not blocking.");
            }
        }
        return new RuleSelection(text.toString(), notes, cut, delivered);
    }

    /**
     * Which of {@code sent} are blocking (increment 4b): a file in the rules folder whose header says so. A malformed
     * header is never blocking, {@code .codespire} has no header, and a file not sent cannot raise a severity.
     */
    public static Set<String> blockingAmong(List<ContextItem> context, List<String> sent) {
        Set<String> blocking = new LinkedHashSet<>();
        for (ContextItem item : context) {
            if (ContextItem.RULE.equals(item.kind()) && sent.contains(item.title())
                    && !RuleFile.MAIN.equals(item.title()) && RuleFileHeader.parse(item.body()).blocking()) {
                blocking.add(item.title());
            }
        }
        return Collections.unmodifiableSet(blocking);
    }

    /** A file name in a code span on one line; a backtick or a line break in it would end the span early. */
    static String code(String name) {
        return "`" + name.replace('`', '\'').replace('\r', ' ').replace('\n', ' ') + "`";
    }
}
