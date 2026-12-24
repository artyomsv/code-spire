package dev.codespire.worksource;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The factory and reviewer commands a person may type, recognised by the first word of a comment. Every adapter, for a
 * ticket or for a pull request, uses this one list, so a command is never read as a takeover in one place and as a
 * command in another. Recognising a word grants nothing and says nothing about its arguments.
 */
public final class SlashCommand {
    public static final String APPROVE = "approve";
    public static final String REJECT = "reject";
    public static final String FIX = "fix";
    private static final Pattern FIRST_WORD =
            Pattern.compile("/(approve|reject|fix|review|finding)(?=\\s|$)", Pattern.CASE_INSENSITIVE);

    private SlashCommand() {}

    /** The command word in lower case, or null for any other text. A command quoted later in a text is not one. */
    public static String word(String text) {
        if (text == null) return null;
        Matcher first = FIRST_WORD.matcher(text.strip());
        return first.lookingAt() ? first.group(1).toLowerCase(Locale.ROOT) : null;
    }

    /** Whether the word answers a decision. */
    public static boolean answers(String word) {
        return APPROVE.equals(word) || REJECT.equals(word);
    }
}
