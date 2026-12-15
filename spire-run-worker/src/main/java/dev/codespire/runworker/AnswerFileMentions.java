package dev.codespire.runworker;

import java.util.List;

/**
 * Whether a text names the answer file: its variable ({@code SPIRE_ARTIFACT}), its file name ({@code artifact.md}, as the
 * agent entrypoint and the publisher name it), or the reply prompt's heredoc delimiter ({@code SPIRE_REPLY}).
 *
 * <p>A reply run falls back to the agent's final message only when the agent never tried to deliver to the file (seen
 * live on 2026-12-14). An agent that tried and failed, or wrote elsewhere, ends with a note about the file ("I could not
 * write the reply file: permission denied"), and posting that as the reply would hide the failure ARTIFACT_MISSING
 * shows. A tool call's input reaches the fold cut at the timeline's 2,000 characters, so a mention past the cut is not
 * seen.
 */
final class AnswerFileMentions {

    static final List<String> MARKS = List.of("SPIRE_ARTIFACT", "artifact.md", "SPIRE_REPLY");

    private AnswerFileMentions() {
    }

    static boolean in(String text) {
        return text != null && MARKS.stream().anyMatch(text::contains);
    }
}
