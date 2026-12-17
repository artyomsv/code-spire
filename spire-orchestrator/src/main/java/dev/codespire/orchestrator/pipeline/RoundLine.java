package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.orchestrator.repository.BlockApprovalAt;

import java.util.ArrayList;
import java.util.List;

/**
 * What a review says first: its round, the head it read the change since, what the round posts and blocks on, and
 * which open findings do not block (severity ladder, spec section 5). Counts only, never a list: authors' agents read
 * a list as work (stukans/monorepo#2034, stukans/monorepo#2056).
 */
final class RoundLine {

    /** The length of a commit as the line shows it. */
    private static final int SHORT_SHA = 7;

    /**
     * The open findings the line speaks of.
     *
     * @param level       the level that blocks in this round
     * @param belowLevel  open findings the round's raised level stopped counting
     * @param inDocuments open findings that do not count because they are in documents
     */
    record Open(BlockApprovalAt level, int belowLevel, int inDocuments) {
    }

    private RoundLine() {
    }

    /** The line with its blank line after it, or null when there is nothing to say; {@code round} null is unread. */
    static String of(ReviewRound round, String deltaFrom, Open open) {
        List<String> parts = new ArrayList<>();
        if (RoundPrompts.isCommitId(deltaFrom)) {
            parts.add("Reviewed the changes since `" + deltaFrom.substring(0, SHORT_SHA) + "`.");
        }
        if (round != null) {
            addLadder(parts, round, open);
        }
        if (open.inDocuments() > 0) {
            parts.add(open.inDocuments() == 1 ? "1 open finding in a document does not block."
                    : open.inDocuments() + " open findings in documents do not block.");
        }
        if (parts.isEmpty()) {
            return null;
        }
        String number = round == null ? "" : "**Round " + round.number() + ".** ";
        return number + String.join(" ", parts) + "\n\n";
    }

    private static void addLadder(List<String> parts, ReviewRound round, Open open) {
        boolean majorBlocks = open.level() != BlockApprovalAt.BLOCKER;
        switch (round.mode()) {
            case FULL, DELTA -> {
            }
            case MAJOR_BLOCKS -> parts.add(majorSentence(round, open, majorBlocks));
            case BLOCKERS_ONLY -> parts.add("From this round only a new Blocker is posted."
                    + (majorBlocks ? " An open Major from an earlier round still blocks." : ""));
        }
    }

    /** The Major threshold, and how many open findings below Major no longer block. */
    private static String majorSentence(ReviewRound round, Open open, boolean majorBlocks) {
        String line = "From round " + round.majorBlocksFrom() + " only findings at Major and above are posted";
        if (!majorBlocks) {
            return line + ".";
        }
        line += " and block this pull request";
        if (open.belowLevel() == 1) {
            line += "; 1 open finding below Major does not";
        } else if (open.belowLevel() > 1) {
            line += "; " + open.belowLevel() + " open findings below Major do not";
        }
        return line + ".";
    }
}
