package dev.codespire.orchestrator.work;

import dev.codespire.secrets.SecretScrub;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The last facts of one log, looked for from its end. It holds one line at a time, because twelve logs of several MiB
 * are searched at once. Only the steps that failed are read, so no other step's output takes their place; a log that
 * marks no failed step is read whole. An interrupt ends the search: its reader has gone.
 */
final class CheckLogScan {
    /** How an Actions log starts a step and ends a failed one. */
    private static final Pattern STEP = Pattern.compile("^(?:\\S+Z )?##\\[group\\]Run ");
    private static final Pattern STEP_FAILED = Pattern.compile("^(?:\\S+Z )?##\\[error\\]Process completed with exit code \\d");
    /** Longer than a timestamp and either mark. */
    private static final int MARK = 120;
    /** A longer line is a dump, not a diagnostic. */
    private static final int MAX_READ = 768;

    private final SecretScrub scrub;
    private final String text;
    private final List<String> kept = new ArrayList<>();
    private boolean failureMarked;
    private boolean reading;

    CheckLogScan(SecretScrub scrub, String text) {
        this.scrub = scrub;
        this.text = text;
    }

    /** Oldest first. A marked failure without a fact is no fact: the steps around it did not fail. */
    List<String> facts() {
        walk();
        if (!failureMarked) {
            reading = true;
            walk();
        }
        Collections.reverse(kept);
        return List.copyOf(kept);
    }

    private void walk() {
        int end = text.length();
        while (end >= 0 && kept.size() < CheckDiagnostics.MAX_LINES && !Thread.currentThread().isInterrupted()) {
            int start = lineStart(end);
            line(start, end);
            end = start - 1;
        }
    }

    private int lineStart(int end) {
        int start = end;
        while (start > 0 && text.charAt(start - 1) != '\n' && text.charAt(start - 1) != '\r') start--;
        return start;
    }

    private void line(int start, int end) {
        String mark = text.substring(start, Math.min(end, start + MARK));
        if (STEP_FAILED.matcher(mark).find()) {
            failureMarked = true;
            reading = true;
            return;
        }
        if (reading && end - start <= MAX_READ) keep(CheckDiagnostics.scrubbedFact(scrub, text.substring(start, end)));
        if (failureMarked && STEP.matcher(mark).find()) reading = false; // Its first line: the step before it did not fail.
    }

    private void keep(String fact) {
        if (fact != null && fact.length() <= CheckDiagnostics.MAX_LINE && !kept.contains(fact)) kept.add(fact);
    }
}
