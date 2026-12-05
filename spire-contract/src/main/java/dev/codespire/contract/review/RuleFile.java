package dev.codespire.contract.review;

import java.util.List;

/**
 * One repository rule file read from the pull request's target branch: {@code .codespire}, or a file in
 * {@code .codespire.d/} (review quality increment 4a, design §2). Rules are never read from the change under review;
 * see {@code DiffSource.fetchTextFileOnBranch}.
 *
 * <p>{@code text} is null when the file was found but not delivered (over a fetch limit, or unreadable); then
 * {@code note} says why in one line, so the review can name it instead of dropping it silently. The text is untrusted
 * data like every other context item.
 */
public record RuleFile(String name, String text, String note) {

    /** The main rules file at the repository root; it has no header and is always loaded. */
    public static final String MAIN = ".codespire";

    /** The folder of further rule files, each with an optional header. */
    public static final String FOLDER = ".codespire.d";

    /** A delivered file. */
    public static RuleFile of(String name, String text) {
        return new RuleFile(name, text, null);
    }

    /** A file that exists but was not delivered, with the reason. */
    public static RuleFile notDelivered(String name, String note) {
        return new RuleFile(name, null, note);
    }

    public boolean delivered() {
        return text != null;
    }

    /** The header that selects and grades this file; {@code .codespire} has none. */
    public RuleFileHeader header() {
        return MAIN.equals(name) || text == null ? RuleFileHeader.NONE : RuleFileHeader.parse(text);
    }

    /**
     * True for a delivered {@code .codespire.d/} file whose closed header says {@code kind: agent} (review agents,
     * spec §1): it is a repository agent, never a rule, even when the rest of its header cannot be read.
     */
    public boolean agent() {
        return !MAIN.equals(name) && text != null && "agent".equals(RuleFileHeader.declaredKind(text));
    }

    /**
     * The files a message carries, or, for a message written before {@code ruleFiles} existed, its {@code repoRules}
     * text as the one {@code .codespire} file. Empty when there are no rules.
     */
    public static List<RuleFile> orLegacy(List<RuleFile> files, String repoRules) {
        if (files != null && !files.isEmpty()) {
            return files;
        }
        return repoRules == null || repoRules.isBlank() ? List.of() : List.of(of(MAIN, repoRules));
    }

    /** Never the text: a rules file can be long, and it is the repository's content. */
    @Override
    public String toString() {
        return "RuleFile[" + name + (text == null ? ", not delivered: " + note : ", " + text.length() + " chars") + "]";
    }
}
