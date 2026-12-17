package dev.codespire.contract.review;

import java.util.List;

/**
 * The review output. Rides INLINE in events — never stored as a blob (ADR-011).
 * {@code truncated} = some prompt input exceeded its budget and was clipped, so the
 * review is partial (surfaced on the dashboard + the posted summary comment).
 * {@code degraded} = the model's response yielded no structured findings at all, so this is
 * not a review with nothing to report — it is the absence of a review.
 * {@code omittedFiles} = the paths of changed files the model did not fully see because the diff
 * exceeded the review input limit; empty when the diff was not clipped. Never null.
 * {@code clippedInputs} = the names of the prompt inputs cut to their budget ({@code diff}, {@code context},
 * {@code code_context}, {@code prior_findings}); empty on a result written before they were named. Never null.
 * Only a cut diff means a changed line went unseen; a cut context only leaves the model less background.
 *
 * <p>The distinction is the point: a degraded parse posts zero findings, and zero findings is
 * exactly what a clean review posts too. Two different models were once charged for a large diff,
 * returned nothing parseable, and each produced a run the dashboard rendered as done with no
 * findings — the operator had no way to tell a passing review from one that never happened. The
 * summary comment always said so; nothing else did.
 *
 * {@code failedAgents} = the review agents that did not finish when agents ran separately; empty otherwise. Never null.
 * {@code deltaFrom} = the last reviewed head when the model read only the change since it (round-aware re-review,
 * slice 2); null when it read the whole change. The orchestrator names it in the posted round line.
 * {@code declinedMatched} = the new findings the worker did not post because they matched a declined finding
 * (round-aware re-review, slice 3); the posted body names them. Never null.
 * {@code limitHeld} = unused: a worker before 2026-12-16 counted the Majors it listed and did not post at the round
 * limit. Today's worker writes 0 and no reader acts on it; the component stays so old stored results still read.
 * {@code listed} = unused since the severity ladder: a worker before it named the new findings a re-review did not post
 * here, and the post still draws them for an old stored result. Today's worker writes none. Never null.
 * {@code deferred} = the new Blocker, Major and Minor findings this round did not post (severity ladder), most severe
 * first and bounded. The orchestrator stores them for the review page; the posted body only counts them. Never null.
 *
 * <p>Every list after {@code degraded} came later: an older result decodes it empty, and an older reader ignores it.
 */
public record ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                           boolean truncated, boolean degraded, List<String> omittedFiles,
                           List<String> clippedInputs, List<String> ruleNotes, List<String> inputNotes,
                           int unprovenDropped, int verifyDropped, List<FailedAgent> failedAgents,
                           String deltaFrom, List<DroppedMatch> declinedMatched, int limitHeld, List<Finding> listed,
                           List<Finding> deferred) {

    /** The name of the diff in {@link #clippedInputs}. */
    public static final String DIFF_INPUT = "diff";

    /**
     * The summary of a Re-run that made no model call: the head was reviewed completely before and no finding is open
     * (round-aware re-review, slice 3). Its usage is null, and nothing is charged.
     */
    public static final String NO_CALL_SUMMARY =
            "Nothing changed since the last review and no finding is open, so the model was not called.";

    /** The name of the repository rules in {@link #clippedInputs}. */
    public static final String RULES_INPUT = "rules";

    public ReviewResult {
        findings = findings == null ? null : List.copyOf(findings);
        omittedFiles = omittedFiles == null ? List.of() : List.copyOf(omittedFiles);
        clippedInputs = clippedInputs == null ? List.of() : List.copyOf(clippedInputs);
        ruleNotes = ruleNotes == null ? List.of() : List.copyOf(ruleNotes);
        inputNotes = inputNotes == null ? List.of() : List.copyOf(inputNotes);
        failedAgents = failedAgents == null ? List.of() : List.copyOf(failedAgents);
        declinedMatched = declinedMatched == null ? List.of() : List.copyOf(declinedMatched);
        listed = listed == null ? List.of() : List.copyOf(listed);
        deferred = deferred == null ? List.of() : List.copyOf(deferred);
    }

    /** Convenience: no finding kept for later — every result written before the severity ladder. */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs, List<String> ruleNotes, List<String> inputNotes,
                        int unprovenDropped, int verifyDropped, List<FailedAgent> failedAgents, String deltaFrom,
                        List<DroppedMatch> declinedMatched, int limitHeld, List<Finding> listed) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes, inputNotes,
                unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, List.of());
    }

    /** The same result, keeping {@code kept} as the new findings this round did not post; the rest is carried over. */
    public ReviewResult withDeferred(List<Finding> kept) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed,
                kept);
    }

    /** Convenience: no finding listed as data — every result written before artyomsv/code-spire#529. */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs, List<String> ruleNotes, List<String> inputNotes,
                        int unprovenDropped, int verifyDropped, List<FailedAgent> failedAgents, String deltaFrom,
                        List<DroppedMatch> declinedMatched, int limitHeld) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes, inputNotes,
                unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, List.of());
    }

    /** The same result, listing {@code named} as the new findings not posted; the rest is carried over. */
    public ReviewResult withListed(List<Finding> named) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, named, deferred);
    }

    /** Convenience: nothing held back by the round limit — every result written before slice 4. */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs, List<String> ruleNotes, List<String> inputNotes,
                        int unprovenDropped, int verifyDropped, List<FailedAgent> failedAgents, String deltaFrom,
                        List<DroppedMatch> declinedMatched) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes, inputNotes,
                unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, 0);
    }

    /** The same result, counting {@code held} Major-and-above findings the round limit kept from being posted. */
    public ReviewResult withLimitHeld(int held) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, held, listed, deferred);
    }

    /** Convenience: nothing matched a declined finding — every result written before slice 3. */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs, List<String> ruleNotes, List<String> inputNotes,
                        int unprovenDropped, int verifyDropped, List<FailedAgent> failedAgents, String deltaFrom) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes, inputNotes,
                unprovenDropped, verifyDropped, failedAgents, deltaFrom, List.of());
    }

    /** The same result, naming the new findings left out because they matched a declined one (slice 3). */
    public ReviewResult withDeclinedMatched(List<DroppedMatch> replacement) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, replacement, limitHeld, listed, deferred);
    }

    /** Convenience: the model read the whole change — every result written before the round line named the delta. */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs, List<String> ruleNotes, List<String> inputNotes,
                        int unprovenDropped, int verifyDropped, List<FailedAgent> failedAgents) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes, inputNotes,
                unprovenDropped, verifyDropped, failedAgents, null);
    }

    /** The same result, saying the model read only the change since {@code deltaFrom}; null for the whole change. */
    public ReviewResult withDeltaFrom(String deltaFrom) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }

    /**
     * Convenience: no agent failed — every result written before review agents increment 2, and every review whose
     * agents ran in one call. {@code failedAgents} names each review agent that did not finish and why; a review with
     * one never approves (review agents, spec §6).
     */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs, List<String> ruleNotes, List<String> inputNotes,
                        int unprovenDropped, int verifyDropped) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes, inputNotes,
                unprovenDropped, verifyDropped, List.of());
    }

    /** The same result, naming the review agents that did not finish; the other components are carried over. */
    public ReviewResult withFailedAgents(List<FailedAgent> failedAgents) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }

    /**
     * Convenience: none dropped as unproven — every result written before review quality increment 7a.
     * {@code unprovenDropped} counts the MINOR or higher findings the model gave without a failure scenario, which
     * the worker left out; the posted summary says how many.
     */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs, List<String> ruleNotes, List<String> inputNotes) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes, inputNotes, 0);
    }

    /**
     * Convenience: none removed by a verify pass — every result written before review quality increment 7b.
     * {@code verifyDropped} counts the findings a verify pass removed because it could not confirm them against the
     * code (on a harness, the agent's own count from its last step); the posted summary says how many.
     */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs, List<String> ruleNotes, List<String> inputNotes,
                        int unprovenDropped) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes, inputNotes,
                unprovenDropped, 0);
    }

    /** The same result over {@code kept}, counting {@code dropped} findings left out as unproven (7a). */
    public ReviewResult withUnprovenDropped(List<Finding> kept, int dropped) {
        return new ReviewResult(kept, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, dropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }

    /** The same result, counting {@code dropped} findings a verify pass removed (7b); the rest is carried over. */
    public ReviewResult withVerifyDropped(int dropped) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, dropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }

    /**
     * Convenience: no input notes — every result written before review quality increment 6a. {@code inputNotes} are
     * one-line Markdown notes about review inputs that could not be read (CI checks, a check's log, code scanning
     * alerts), which the posted summary lists; they never come from the model.
     */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs, List<String> ruleNotes) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes, List.of());
    }

    /** The same result with notes about inputs that could not be read; the other components are carried over. */
    public ReviewResult withInputNotes(List<String> inputNotes) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }

    /**
     * Convenience: no rule notes — every result written before review quality increment 4a. {@code ruleNotes} are
     * one-line Markdown notes about the repository's rule files (one not sent, one with a header that could not be
     * read), which the posted summary lists; they never come from the model.
     */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles,
                        List<String> clippedInputs) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, List.of(), List.of());
    }

    /** The same result with notes about the repository's rule files; the other components are carried over. */
    public ReviewResult withRuleNotes(List<String> ruleNotes) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }

    /** Convenience: no named inputs — every result written before the clipped inputs were named. */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded, List<String> omittedFiles) {
        this(findings, summary, usage, truncated, degraded, omittedFiles, List.of());
    }

    /** Convenience: no omitted files — every result written before the review input limit existed. */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                        boolean truncated, boolean degraded) {
        this(findings, summary, usage, truncated, degraded, List.of());
    }

    /** Convenience: a complete (non-truncated) result — the common case. */
    public ReviewResult(List<Finding> findings, String summary, ModelUsage usage) {
        this(findings, summary, usage, false, false);
    }

    /**
     * A run that produced no usable findings, carrying only the explanation.
     *
     * <p>Named rather than {@code new ReviewResult(List.of(), summary, usage, false, true)}: two
     * adjacent positional booleans at a call site cannot be read without the constructor open
     * beside them, and transposing them would report the absence of a review as a clipped diff.
     */
    public static ReviewResult degraded(String summary, ModelUsage usage) {
        return new ReviewResult(List.of(), summary, usage, false, true);
    }

    /**
     * The same result, marked as reviewing a clipped diff.
     *
     * <p>A wither rather than a {@code new ReviewResult(...)} at the call site. Every rebuild that
     * re-lists components silently drops any component the call site predates — and it still
     * compiles, because the shorter convenience constructors remain valid. Both rebuild sites in the
     * worker dropped {@code degraded} the moment it was added, for exactly that reason. Enumerating
     * the components here instead means the next component is a compile error in one place.
     */
    public ReviewResult withTruncated(boolean truncated) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }

    /**
     * The same result, naming the files the model did not fully see. Does not set {@code truncated}: the caller
     * says whether anything was clipped, since a clipped context can make a review partial with every file seen.
     */
    public ReviewResult withOmittedFiles(List<String> omittedFiles) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }

    /**
     * The same result, naming the prompt inputs that were cut to their budget. Does not set {@code truncated}, as
     * {@link #withOmittedFiles} does not.
     */
    public ReviewResult withClippedInputs(List<String> clippedInputs) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, List.of());
    }

    /**
     * Whether the model may not have seen every changed line: files were skipped or cut, the diff was clipped, or the
     * result is clipped without naming what (written before the inputs were named), read as the worst case. A cut
     * context, code context or prior-findings list alone is not this: every changed line was still reviewed.
     */
    public boolean diffNotWhole() {
        if (!omittedFiles.isEmpty() || clippedInputs.contains(DIFF_INPUT)) {
            return true;
        }
        return truncated && clippedInputs.isEmpty();
    }

    /** The same result with another summary — a review that started before CI finished says so in it. */
    public ReviewResult withSummary(String summary) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }

    /** The same result over a different finding list — the reconcile path drops anchor collisions. */
    public ReviewResult withFindings(List<Finding> findings) {
        return new ReviewResult(findings, summary, usage, truncated, degraded, omittedFiles, clippedInputs, ruleNotes,
                inputNotes, unprovenDropped, verifyDropped, failedAgents, deltaFrom, declinedMatched, limitHeld, listed, deferred);
    }
}
