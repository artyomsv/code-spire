package dev.codespire.runtime;

import java.util.regex.Pattern;

/**
 * Terminal colour and cursor codes, removed from a sign-in unit's output line before it leaves an arm.
 *
 * <p>The vendor CLI writes to a terminal and colours the link and the code. Those escapes are meaningless to every
 * caller: one shows the line on a web page, another matches the code against a shape. They break both: the page
 * renders the escapes, and the match fails because a colour code ends in a letter that sits flush against the code's
 * first character. Every arm strips the same way, so the dashboard reads one shape of line.
 */
public final class TerminalText {

    private static final Pattern ANSI = Pattern.compile("\\u001B\\[[0-9;]*[a-zA-Z]");

    private TerminalText() {
    }

    /** The line without its escape codes and trailing white space. A blank result is the caller's to drop. */
    public static String strip(String line) {
        return ANSI.matcher(line).replaceAll("").stripTrailing();
    }
}
