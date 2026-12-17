package dev.codespire.worker.pipeline;

import java.util.List;

/**
 * The notes a review writes about its agents (review agents, spec §5): the count line {@link FindingMerge} adds, one
 * line per agent that did not finish, and a harness entry's note about one agent. They travel in
 * {@code ReviewResult.ruleNotes}, so no wire type changes, and are told apart here by the prefix they are written with:
 * the posted summary prints them under their own "Agents" heading, not under "Rule files".
 */
final class AgentNotes {

    /** The count line: {@code Agents: `security` 2, `tests` 0.} */
    static final String COUNTS = "Agents: ";

    /** A line about one agent: {@code Agent `tests` did not finish: ….} */
    static final String ONE_AGENT = "Agent `";

    private AgentNotes() {
    }

    /** The notes about agents, the count line without its prefix, since the heading names it. */
    static List<String> of(List<String> notes) {
        return notes.stream().filter(AgentNotes::isAgentNote).map(AgentNotes::shown).toList();
    }

    /** The other notes: the rule files. */
    static List<String> withoutAgents(List<String> notes) {
        return notes.stream().filter(note -> !isAgentNote(note)).toList();
    }

    private static boolean isAgentNote(String note) {
        return note.startsWith(COUNTS) || note.startsWith(ONE_AGENT);
    }

    private static String shown(String note) {
        return note.startsWith(COUNTS) ? note.substring(COUNTS.length()) : note;
    }
}
