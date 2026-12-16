package dev.codespire.llm;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The parsed follow-up reply: the text to post and the model's decision on the thread's finding (round-aware
 * re-review, slice 3). The decision is a last line {@code DECISION: withdrawn}, {@code DECISION: stands} or
 * {@code DECISION: fixed}; it is removed from the text, so it never reaches the forge. Only withdrawn declines a
 * finding: fixed leaves it to the next review, which checks the code. Any other answer is {@link Decision#NONE} with its
 * text kept.
 */
public record FollowUpAnswer(String text, Decision decision) {

    /** What the reply decided about the thread's finding. */
    public enum Decision { NONE, STANDS, WITHDRAWN, FIXED }

    private static final Pattern DECISION_LINE = Pattern.compile("(?i)^\\s*DECISION:\\s*(withdrawn|stands|fixed)\\s*$");

    public static FollowUpAnswer of(String rawModelText) {
        String text = rawModelText == null ? "" : rawModelText.trim();
        int lastBreak = text.lastIndexOf('\n');
        Matcher line = DECISION_LINE.matcher(text.substring(lastBreak + 1));
        if (!line.matches()) {
            return new FollowUpAnswer(text, Decision.NONE);
        }
        Decision decision = Decision.valueOf(line.group(1).toUpperCase(Locale.ROOT)); // only the pattern's three
        return new FollowUpAnswer(lastBreak < 0 ? "" : text.substring(0, lastBreak).trim(), decision);
    }
}
