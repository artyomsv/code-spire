package dev.codespire.orchestrator.work;

import dev.codespire.secrets.SecretScrub;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The last facts of one log, looked for from its end. It holds one line at a time, because twelve logs of several MiB
 * are searched at once. Only the steps that failed are read, so no other step's output takes their place; a log that
 * marks no failed step is read whole. The group that opens a step repeats its command and environment, which say nothing
 * about the failure, so it is never read; a group the step itself printed is. An interrupt ends the search: its reader has gone.
 */
final class CheckLogScan {
    /** How an Actions log ends a failed step. */
    private static final Pattern STEP_FAILED = Pattern.compile("^(?:\\S+Z )?##\\[error\\]Process completed with exit code \\d");
    private static final Pattern GROUP = Pattern.compile("^(?:\\S+Z )?##\\[group\\](?<command>Run )?");
    /**
     * What only the runner's own group has: the shell it runs a command in, or an action as its title ("owner/action@ref",
     * one in a dot directory of the repository, or an image as a URL).
     */
    private static final Pattern SHELL = Pattern.compile("^(?:\\S+Z )?shell: \\S");
    private static final Pattern ACTION = Pattern.compile("##\\[group\\]Run (?:[\\w.-]+/[\\w./-]+@\\S+|\\./\\.[\\w-]+/\\S+|\\w+://\\S+)$");
    private static final Pattern GROUP_END = Pattern.compile("^(?:\\S+Z )?##\\[endgroup\\]");
    /** Longer than a timestamp, a mark and an action's name. */
    private static final int MARK = 300;
    /** A longer line is a dump, not a diagnostic. */
    private static final int MAX_READ = 768;

    private final SecretScrub scrub;
    private final String text;
    private final UnaryOperator<String> verify;
    private final List<String> kept = new ArrayList<>();
    /** Facts inside a group whose first line is not reached yet, so whose group it is, is not known. */
    private final List<String> grouped = new ArrayList<>();
    private final CheckSignals signals = new CheckSignals();
    private final CheckSignals groupSignals = new CheckSignals();
    private boolean classify;
    private boolean inGroup;
    private boolean shellNamed;
    private boolean failureMarked;
    private boolean reading;

    CheckLogScan(SecretScrub scrub, String text) {
        this(scrub, text, UnaryOperator.identity());
    }

    CheckLogScan(SecretScrub scrub, String text, UnaryOperator<String> verify) {
        this.verify = verify;
        this.scrub = scrub;
        this.text = text;
    }

    /** The text of a tail that was cut, from its first whole line: "NotMain.java:42" cut in the name reads as another file. */
    static String fromFirstWholeLine(String cut) {
        int end = 0;
        while (end < cut.length() && cut.charAt(end) != '\n' && cut.charAt(end) != '\r') end++;
        return cut.substring(end);
    }

    CheckDiagnostics.Log direct() {
        classify = true;
        return new CheckDiagnostics.Log(facts(), signals.result());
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

    /** A group the text starts in has no first line to tell whose it is, so what it holds is left out. */
    private void walk() {
        discardGroup();
        int end = text.length();
        while (end >= 0 && kept.size() < CheckDiagnostics.MAX_LINES && !Thread.currentThread().isInterrupted()) {
            int start = lineStart(end);
            line(start, end);
            end = start - 1;
            if (end > 0 && text.charAt(end) == '\n' && text.charAt(end - 1) == '\r') end--;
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
            signals.boundary();
            failureMarked = true;
            reading = true;
            return;
        }
        Matcher group = GROUP.matcher(mark);
        if (group.find()) {
            groupStart(group, start, end);
        } else if (GROUP_END.matcher(mark).find()) {
            includeGroup(); // A second end without a first line: what was held is plain output.
            inGroup = true;
        } else {
            shellNamed |= inGroup && SHELL.matcher(mark).find();
            read(start, end);
        }
    }

    /** A tool can call its own group "Run tests": only the runner's opens a step. */
    private void groupStart(Matcher group, int start, int end) {
        boolean command = group.group("command") != null;
        if (command && (shellNamed || ACTION.matcher(text.substring(start, Math.min(end, start + MARK))).find())) {
            discardGroup();
            if (failureMarked) reading = false; // The step before it did not fail.
            return;
        }
        includeGroup();
        if (!command) read(start + group.end(), end); // The title can name the failed test.
    }

    private void read(int start, int end) {
        if (!reading) return;
        CheckSignals current = inGroup ? groupSignals : signals;
        if (end - start > MAX_READ) {
            current.boundary();
            return;
        }
        String line = text.substring(start, end);
        keep(CheckDiagnostics.scrubbedFact(scrub, line));
        if (classify && kept.isEmpty()) current.line(scrub, line);
    }

    private void includeGroup() {
        signals.include(groupSignals);
        grouped.stream().filter(fact -> kept.size() < CheckDiagnostics.MAX_LINES).forEach(kept::add);
        discardGroup();
    }

    private void discardGroup() {
        signals.boundary();
        groupSignals.clear();
        grouped.clear();
        inGroup = false;
        shellNamed = false;
    }

    private void keep(String fact) {
        if (fact == null || fact.length() > CheckDiagnostics.MAX_LINE) return;
        fact = verify.apply(fact);
        if (fact.isEmpty() || kept.contains(fact) || grouped.contains(fact)) return;
        if (!inGroup) kept.add(fact);
        else if (grouped.size() < CheckDiagnostics.MAX_LINES) grouped.add(fact);
    }
}
