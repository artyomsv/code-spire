package dev.codespire.runworker;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a reply run's agent did with the answer file, read from text: whether a final message names it, and whether a
 * tool call wrote it.
 *
 * <p>A reply run falls back to the agent's final message only when the agent never tried to write the file (seen live
 * on 2026-12-14). An agent that tried and failed, or wrote elsewhere, ends with a note about the file ("I could not
 * write the reply file: permission denied"), and posting that as the reply would hide the failure ARTIFACT_MISSING
 * shows. Naming the file is not trying: measured on 2026-12-15, an agent ran {@code printenv SPIRE_ARTIFACT}, then said
 * its reply and wrote nothing, and counting that as an attempt lost the reply. So only a write counts: a shell redirect
 * or {@code tee} into the file, a heredoc with the reply prompt's delimiter, or a file-writing tool whose path is the
 * file. A write by another command ({@code cp}, {@code mv}, a script) is not seen. A tool call's input reaches the fold
 * cut at the timeline's 2,000 characters, so a write past the cut is not seen either.
 */
final class AnswerFile {

    /** The answer file's variable, its file name (as the agent entrypoint and the publisher name it), the delimiter. */
    static final List<String> MARKS = List.of("SPIRE_ARTIFACT", "artifact.md", "SPIRE_REPLY");

    /** The file-writing tools an agent may call with a path instead of a shell command. */
    static final Set<String> WRITE_TOOLS = Set.of("Write", "Edit", "MultiEdit", "NotebookEdit");

    /** The file as a shell names it, after the optional quote; the input is JSON, so a quote may come escaped. */
    private static final String TARGET = "\\\\?[\"']?(?:\\$\\{?SPIRE_ARTIFACT\\}?|[^\\s\"'\\\\;|&]*artifact\\.md)";

    /** {@code > file}, {@code >> file}, {@code >| file}, {@code tee file} or {@code tee -a file}. */
    private static final Pattern SHELL_WRITE = Pattern.compile("(?:>>?\\|?|\\btee(?:\\s+-a)?)\\s*" + TARGET);

    /** A heredoc with the reply prompt's delimiter, quoted or not: the prompt's own command. */
    private static final Pattern REPLY_HEREDOC = Pattern.compile("<<-?\\s*\\\\?[\"']?SPIRE_REPLY");

    /** A path field of a file-writing tool's input that names the file. */
    private static final Pattern WRITE_PATH = Pattern.compile(
            "\"\\w*path\"\\s*:\\s*\"[^\"]*(?:artifact\\.md|SPIRE_ARTIFACT)");

    private AnswerFile() {
    }

    /** Whether a final message names the file: then it says what happened to the file, and is never the reply. */
    static boolean namedIn(String text) {
        return text != null && MARKS.stream().anyMatch(text::contains);
    }

    /** Whether one tool call, by its name and its input as the timeline keeps it, wrote the answer file. */
    static boolean writtenBy(String tool, String input) {
        if (input == null) {
            return false;
        }
        if (WRITE_TOOLS.contains(tool)) {
            return WRITE_PATH.matcher(input).find();
        }
        return SHELL_WRITE.matcher(input).find() || REPLY_HEREDOC.matcher(input).find();
    }
}
