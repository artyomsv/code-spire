package dev.codespire.orchestrator.web;

import java.util.Locale;

/**
 * What a person searches a list for, matched in memory because the searched text is stored encrypted. The rules are those
 * of {@link LikePattern}: plain text, found anywhere, in either letter case, of at most {@value LikePattern#MAX_LENGTH}
 * characters.
 *
 * <p>The words can quote a ticket. So this is a class with no {@code toString}, and a log line that names it shows none.
 */
public final class SearchText {

    private final String folded;

    private SearchText(String folded) {
        this.folded = folded;
    }

    /** The search a request names, or null when it names none. */
    public static SearchText parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        // As isBlank counts them: trim() also removes control characters, and could leave no words at all.
        String trimmed = text.strip();
        LikePattern.requireShort(trimmed);
        return new SearchText(fold(trimmed));
    }

    /** Whether {@code text} has these words; a text that is not known has none. */
    public boolean isIn(String text) {
        return text != null && fold(text).contains(folded);
    }

    /** As {@link #isIn}, for a ticket number: screens and trackers write it as {@code #42}, and it is stored as {@code 42}. */
    public boolean isInNumber(String number) {
        boolean marked = folded.length() > 1 && folded.startsWith("#");
        return number != null && fold(number).contains(marked ? folded.substring(1) : folded);
    }

    /** Upper case, because it makes one letter of both forms of the Greek sigma, and SS of the German sharp s. */
    private static String fold(String text) {
        return text.toUpperCase(Locale.ROOT);
    }
}
