package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.ClippedInputs;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ReviewResult;

import java.util.List;

/**
 * The note at the top of a posted summary when something was cut to fit. A cut diff is a "Partial review" and names
 * the files the model did not fully see (review input limit design, 2026-11-26); a cut background input (the linked
 * context, the code definitions, the earlier findings) says what was cut and that every changed line was still
 * reviewed, since it does not hold the verdict (context cut design, 2026-11-27).
 */
final class PartialReviewNote {

    /** Past this many paths the note says how many more, so a huge pull request does not bury the review. */
    static final int MAX_LISTED = 20;

    private PartialReviewNote() {
    }

    /** The note for a truncated result, then the rule file, input and agent notes; empty when there is none. */
    static String markdown(ReviewResult result) {
        return failedAgents(result.failedAgents()) + partial(result)
                + ruleNotes(AgentNotes.withoutAgents(result.ruleNotes())) + inputNotes(result.inputNotes())
                + agentNotes(AgentNotes.of(result.ruleNotes())) + unproven(result.unprovenDropped())
                + verified(result.verifyDropped()) + DeclinedSection.matched(result.declinedMatched());
    }

    /**
     * The review agents that did not finish (review agents, spec §6), first: their findings are missing, so the review
     * does not approve. Each name and reason is the worker's text, never the model's; a reason may quote an error, so
     * it is kept on one line and out of a code span.
     */
    static String failedAgents(List<FailedAgent> failed) {
        if (failed.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder("> **Not every agent finished:** the findings below are those of the "
                + "agents that did, and this review does not approve. A Re-run runs every agent again.\n>\n");
        for (FailedAgent agent : failed) {
            out.append("> - `").append(oneLine(agent.agent()).replace("`", "'")).append("`: ")
                    .append(oneLine(agent.reason())).append('\n');
        }
        return out.append('\n').toString();
    }

    private static String oneLine(String text) {
        return text == null ? "" : text.replace('\r', ' ').replace('\n', ' ');
    }

    /**
     * How many findings the review's self-check removed because it could not confirm them against the code (review
     * quality increment 7b). On a harness the count is the agent's own report.
     */
    static String verified(int dropped) {
        if (dropped <= 0) {
            return "";
        }
        return "> **Note:** the review's self-check removed " + dropped + (dropped == 1 ? " finding" : " findings")
                + " it could not confirm against the code.\n\n";
    }

    /**
     * The repository rule files the review must name (review quality increment 4a): one not sent for the budget, one
     * over a fetch limit, one whose header could not be read. Each note is built by the worker, never by the model,
     * and quotes the file name in a code span.
     */
    static String ruleNotes(List<String> notes) {
        return listed("Rule files", notes);
    }

    /**
     * The inputs the review could not read (review quality increment 6a): the CI checks, a failed check's log, the
     * code scanning alerts. Each note is built by the worker, never by the model.
     */
    static String inputNotes(List<String> notes) {
        return listed("Inputs not read", notes);
    }

    /**
     * The review's agents (review agents, spec §5): each one's finding count, and each that did not finish. Each note
     * is built by the worker, never by the model.
     */
    static String agentNotes(List<String> notes) {
        return listed("Agents", notes);
    }

    private static String listed(String heading, List<String> notes) {
        if (notes.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder("> **" + heading + ":**\n>\n");
        int listed = Math.min(MAX_LISTED, notes.size());
        for (int i = 0; i < listed; i++) {
            out.append("> - ").append(notes.get(i).replace("\n", " ")).append('\n');
        }
        int more = notes.size() - listed;
        if (more > 0) {
            out.append(">\n> and ").append(more).append(more == 1 ? " more note.\n" : " more notes.\n");
        }
        return out.append('\n').toString();
    }

    /** How many findings were left out for naming no failure scenario (review quality increment 7a). */
    static String unproven(int dropped) {
        if (dropped <= 0) {
            return "";
        }
        return "> **Note:** " + dropped + (dropped == 1 ? " finding was" : " findings were")
                + " left out because " + (dropped == 1 ? "it named" : "they named")
                + " no concrete failure scenario.\n\n";
    }

    private static String partial(ReviewResult result) {
        if (!result.truncated()) {
            return "";
        }
        String background = ClippedInputs.backgroundInWords(result);
        if (!result.diffNotWhole()) {
            return "> **Note:** some background did not fit this review's budget and was cut: " + background
                    + ". Every changed line was reviewed.\n\n";
        }
        String diffNote = diffNote(result);
        if (background == null) {
            return diffNote + "\n";
        }
        return diffNote + ">\n> Also cut to fit: " + background + ".\n\n";
    }

    private static String diffNote(ReviewResult result) {
        if (!result.omittedFiles().isEmpty()) {
            return filesNote(result.omittedFiles());
        }
        if (result.clippedInputs().isEmpty()) {
            // A result written before the cut inputs were named: what was cut is unknown.
            return "> **Partial review:** some of this review's input exceeded its budget and was "
                    + "truncated — what did not fit was not reviewed.\n";
        }
        return "> **Partial review:** this PR's diff exceeded the review input limit and its end was cut, so the "
                + "model did not see every changed line.\n";
    }

    private static String filesNote(List<String> omittedFiles) {
        StringBuilder note = new StringBuilder("> **Partial review:** this PR's diff exceeded the review input "
                + "limit (the model's input window or the Review diff limit setting), so the model did not fully "
                + "see these files:\n>\n");
        int listed = Math.min(MAX_LISTED, omittedFiles.size());
        for (int i = 0; i < listed; i++) {
            // A path is author-supplied: a backtick in it would end the code span and let the rest read as Markdown.
            note.append("> - `").append(omittedFiles.get(i).replace("`", "'")).append("`\n");
        }
        int more = omittedFiles.size() - listed;
        if (more > 0) {
            note.append(">\n> and ").append(more).append(more == 1 ? " more file.\n" : " more files.\n");
        }
        return note.toString();
    }
}
