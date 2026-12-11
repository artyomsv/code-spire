package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.llm.DecidedFindings;
import dev.codespire.llm.DiffBudget;
import dev.codespire.llm.ReviewPromptBuilder;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.scm.FilePatch;

import java.util.List;

/**
 * What a review call reads in its round (round-aware re-review, slice 2, spec §4): from round 2 the change since the
 * last reviewed head, cut to the pull request's files, with a paragraph that says so; else the whole change. From the
 * repository's round threshold the round text also holds the severity sentence. The delta is read only when the last
 * posted review read the whole change ({@link PriorRun#complete()}): otherwise files that review never saw would never
 * be read. The scope bound (slice 1) still decides which findings are kept.
 *
 * @param patches   the diff the model reads
 * @param roundText the locked text for the end of the system message; empty for none
 * @param from      the last reviewed head when {@code patches} is the change since it; null for the whole change.
 *                  The result carries it, so the posted round line can say what was read
 */
record ReviewDelta(List<FilePatch> patches, String roundText, String from) {

    ReviewDelta {
        patches = List.copyOf(patches);
    }

    /** The whole change: nothing was cut to a delta. */
    ReviewDelta(List<FilePatch> patches, String roundText) {
        this(patches, roundText, null);
    }

    /** {@code result} saying what this round read ({@link ReviewResult#deltaFrom}). */
    ReviewResult named(ReviewResult result) {
        return from == null ? result : result.withDeltaFrom(from);
    }

    /**
     * The API review call's prompt: {@code input} with this round's diff in place of its own, the pull request's
     * declined findings (the prior run's) added to its already reported ones, and the round text at the end of the
     * system message.
     */
    ReviewPromptBuilder.Built reviewPrompt(GenerateReview command, ReviewPromptBuilder.ReviewInput input,
                                           DiffBudget.Limits limits) {
        List<DecidedFinding> decided = command.priorRun() == null ? List.of() : command.priorRun().decided();
        return ReviewPromptBuilder.buildWithAdditions(new ReviewPromptBuilder.ReviewInput(input.pr(), patches,
                input.context(), DecidedFindings.withReported(input.alreadyReported(), decided)),
                ReviewPromptBuilder.review(command.reviewPrompt(), command.lensAdditions()).withRoundText(roundText),
                limits);
    }

    /**
     * @param diff  the inter-head diff, limited to the pull request's files when its diff was usable
     * @param round the review's round; null (an orchestrator from before rounds) reads the whole change, as today
     * @param prior the last posted run; null on a first review
     * @param whole the pull request's whole diff
     */
    static ReviewDelta of(InterHeadDiff diff, ReviewRound round, PriorRun prior, List<FilePatch> whole) {
        if (round == null || round.mode() == ReviewRound.Mode.FULL) {
            return new ReviewDelta(whole, "");
        }
        if (prior != null && prior.complete() && diff instanceof InterHeadDiff.Changed changed && changed.cut()
                && !changed.patches().isEmpty() && RoundPrompts.isCommitId(changed.priorHead())) {
            return new ReviewDelta(changed.patches(), RoundPrompts.text(changed.priorHead(), round.majorBlocks()),
                    changed.priorHead());
        }
        return new ReviewDelta(whole, RoundPrompts.text(null, round.majorBlocks()));
    }
}
