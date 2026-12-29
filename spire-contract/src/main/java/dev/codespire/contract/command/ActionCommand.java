package dev.codespire.contract.command;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.CodeReferences;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Action commands go to workers/adapters — they cause side effects and produce
 * integration result events (CONTRACT §5). Workers are idempotent by
 * causationId and pre-check run staleness before expensive/visible actions
 * (ADR-013).
 *
 * <p>The {@code type} discriminator is the cs.commands Kafka wire format
 * (CONTRACT §9/§11 — renames are breaking wire changes).
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        // explicit names: nested records would otherwise get "Outer$Inner" ids
        @JsonSubTypes.Type(value = ActionCommand.FetchDiff.class, name = "FetchDiff"),
        @JsonSubTypes.Type(value = ActionCommand.GatherContext.class, name = "GatherContext"),
        @JsonSubTypes.Type(value = ActionCommand.GenerateReview.class, name = "GenerateReview"),
        @JsonSubTypes.Type(value = ActionCommand.VerifyFindings.class, name = "VerifyFindings"),
        @JsonSubTypes.Type(value = ActionCommand.GenerateAgentReview.class, name = "GenerateAgentReview"),
        @JsonSubTypes.Type(value = ActionCommand.MergeFindings.class, name = "MergeFindings"),
        @JsonSubTypes.Type(value = ActionCommand.PostComments.class, name = "PostComments"),
        @JsonSubTypes.Type(value = ActionCommand.AnswerFollowUp.class, name = "AnswerFollowUp"),
        @JsonSubTypes.Type(value = ActionCommand.NotifyTurnCap.class, name = "NotifyTurnCap"),
        @JsonSubTypes.Type(value = ActionCommand.NotifyArchived.class, name = "NotifyArchived"),
        @JsonSubTypes.Type(value = ActionCommand.LabelChecksFailed.class, name = "LabelChecksFailed"),
        @JsonSubTypes.Type(value = ActionCommand.ConfirmFinding.class, name = "ConfirmFinding"),
        @JsonSubTypes.Type(value = ActionCommand.RefuseFinding.class, name = "RefuseFinding"),
        @JsonSubTypes.Type(value = ActionCommand.PrepareHarnessReview.class, name = "PrepareHarnessReview"),
        @JsonSubTypes.Type(value = ActionCommand.FinishHarnessReview.class, name = "FinishHarnessReview"),
        @JsonSubTypes.Type(value = ActionCommand.PrepareHarnessReply.class, name = "PrepareHarnessReply"),
        @JsonSubTypes.Type(value = ActionCommand.PostHarnessReply.class, name = "PostHarnessReply")
})
public sealed interface ActionCommand {

    String reviewId();

    /**
     * Opaque, KEK-encrypted SCM credential the worker needs to execute this
     * command (ADR-015) — base64 Tink ciphertext of an {@link dev.codespire.contract.scm.ScmCredential},
     * resolved and packed by the orchestrator from the provider registry. Only
     * the credential-bearing commands carry it; {@code null} means "use the stub
     * SCM" (dev/observe). Never logged.
     */
    default String scmCredential() {
        return null;
    }

    /**
     * Opaque, KEK-encrypted LLM credential (ADR-018) — base64 Tink ciphertext of an
     * {@link dev.codespire.contract.llm.LlmCredential}, resolved and packed by the
     * orchestrator from the LLM provider registry (global default). Only
     * {@link GenerateReview} carries it; {@code null} means "use the stub LLM"
     * (dev/test). Never logged.
     */
    default String llmCredential() {
        return null;
    }

    /**
     * Opaque, KEK-encrypted context-source credentials — base64 Tink ciphertext of a
     * {@code List<}{@link dev.codespire.contract.context.ContextCredential}{@code >}, packed by
     * the orchestrator from EVERY enabled row of the context-provider registry (no single default; a
     * PR's references are matched against all of them). Only {@link GatherContext} carries it;
     * {@code null} means "no context source configured" — the worker still assembles (an empty/rules-only
     * context). Never logged.
     */
    default String contextCredential() {
        return null;
    }

    /**
     * {@code untrustedPullRequest} is the orchestrator's provenance answer (step 8b): true for a fork or unknown
     * provenance, and the worker then also reads the pull request's comments and reports who wrote each link. False
     * for a same-repository pull request and for every command sent before the field existed, so those read no
     * comments. {@code run} is the review round that sent it, which its result names again; null from an older orchestrator.
     */
    record FetchDiff(String reviewId, RepoRef repo, long prId, String commit,
                     String scmCredential, boolean untrustedPullRequest, Integer run) implements ActionCommand {

        // Without the round: the sender sets it with withRun, and any replayed record.
        public FetchDiff(String reviewId, RepoRef repo, long prId, String commit,
                         String scmCredential, boolean untrustedPullRequest) {
            this(reviewId, repo, prId, commit, scmCredential, untrustedPullRequest, null);
        }

        /** This command as the round's own; every other component is carried over. */
        public FetchDiff withRun(Integer round) {
            return new FetchDiff(reviewId, repo, prId, commit, scmCredential, untrustedPullRequest, round);
        }
    }

    /**
     * {@code scmType} is the platform the review runs on, so a context provider can tell whether a
     * repo-relative reference (an issue number) belongs to its own host. Null when the review's
     * provider could not be resolved; a provider that needs it then contributes nothing.
     */
    /**
     * {@code repoRules} carries the repository's already-fetched {@code .codespire} rules. The
     * aggregator holds context-provider credentials only, never an SCM one, so the file is read at
     * diff-fetch — where an SCM client already exists — and passed through here.
     *
     * <p>{@code codeReferences} carries the diff's own changed paths and identifiers through from
     * {@code DiffFetched}, kept apart from {@code references} — see {@link CodeReferences}. {@code run} is the review
     * round, as on {@link FetchDiff}.
     */
    record GatherContext(String reviewId, RepoRef repo, long prId, String commit,
                         Set<String> references,
                         String contextCredential,
                         ScmType scmType,
                         String repoRules,
                         CodeReferences codeReferences,
                         List<RuleFile> ruleFiles,
                         List<ContextItem> ciContext, Integer run) implements ActionCommand {

        public GatherContext {
            codeReferences = codeReferences == null ? CodeReferences.empty() : codeReferences;
            ruleFiles = ruleFiles == null ? List.of() : List.copyOf(ruleFiles);
            ciContext = ciContext == null ? List.of() : List.copyOf(ciContext);
        }

        // Without CI context — every construction site before increment 6a and any replayed record.
        public GatherContext(String reviewId, RepoRef repo, long prId, String commit,
                             Set<String> references,
                             String contextCredential,
                             ScmType scmType,
                             String repoRules,
                             CodeReferences codeReferences,
                             List<RuleFile> ruleFiles) {
            this(reviewId, repo, prId, commit, references, contextCredential, scmType, repoRules, codeReferences,
                    ruleFiles, List.of(), null);
        }

        /** This command as the round's own; every other component is carried over. */
        public GatherContext withRun(Integer round) {
            return new GatherContext(reviewId, repo, prId, commit, references, contextCredential, scmType, repoRules,
                    codeReferences, ruleFiles, ciContext, round);
        }

        /** This command with the CI context read at diff-fetch (increment 6a); every other component is carried over. */
        public GatherContext withCiContext(List<ContextItem> items) {
            return new GatherContext(reviewId, repo, prId, commit, references, contextCredential, scmType, repoRules,
                    codeReferences, ruleFiles, items, run);
        }

        // Without rule files — every construction site before increment 4a and any replayed record.
        public GatherContext(String reviewId, RepoRef repo, long prId, String commit,
                             Set<String> references,
                             String contextCredential,
                             ScmType scmType,
                             String repoRules,
                             CodeReferences codeReferences) {
            this(reviewId, repo, prId, commit, references, contextCredential, scmType, repoRules, codeReferences,
                    List.of());
        }

        /**
         * This command with the given rule files ({@code .codespire} plus the selected {@code .codespire.d/} files,
         * read from the target branch at diff-fetch); every other component is carried over.
         */
        public GatherContext withRuleFiles(List<RuleFile> files) {
            return new GatherContext(reviewId, repo, prId, commit, references, contextCredential, scmType, repoRules,
                    codeReferences, files, ciContext, run);
        }

        // Without code references — every existing construction site and any replayed record.
        public GatherContext(String reviewId, RepoRef repo, long prId, String commit,
                             Set<String> references,
                             String contextCredential,
                             ScmType scmType,
                             String repoRules) {
            this(reviewId, repo, prId, commit, references, contextCredential, scmType, repoRules,
                    CodeReferences.empty());
        }
    }

    /**
     * providerOverride is set by the fallback saga on retry; worker re-fetches the diff by commit.
     * priorRun (ADR-019) is non-null only on a follow-up review of an already-posted PR — it
     * switches the worker into the reconcile + review two-call flow. lensAdditions (review quality increment 2b) are
     * the repository's lines under the REVIEW lens bases; null (an older orchestrator) is none. agents (review agents,
     * increment 2) are the run, the depth and the repository agent cap; null (an older orchestrator) reads as
     * {@link ReviewAgents#DEFAULT}, four agents in Economy, never zero.
     */
    record GenerateReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                          int attempt, String providerOverride, String scmCredential,
                          String llmCredential, PriorRun priorRun,
                          PromptTemplate reviewPrompt, PromptTemplate reconcilePrompt,
                          LensAdditions lensAdditions, ReviewAgents agents, ReviewRound reviewRound,
                          int claimRound)
            implements ActionCommand {

        public GenerateReview {
            agents = agents == null ? ReviewAgents.DEFAULT : agents;
        }

        // 15-arg: on the claims that every round of the commit shares (an orchestrator from before claim rounds).
        public GenerateReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                              int attempt, String providerOverride, String scmCredential,
                              String llmCredential, PriorRun priorRun,
                              PromptTemplate reviewPrompt, PromptTemplate reconcilePrompt,
                              LensAdditions lensAdditions, ReviewAgents agents, ReviewRound reviewRound) {
            this(reviewId, repo, prId, commit, contextRef, attempt, providerOverride, scmCredential, llmCredential,
                    priorRun, reviewPrompt, reconcilePrompt, lensAdditions, agents, reviewRound, 0);
        }

        // 14-arg: without the review round (an orchestrator from before rounds; reviewed as today).
        public GenerateReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                              int attempt, String providerOverride, String scmCredential,
                              String llmCredential, PriorRun priorRun,
                              PromptTemplate reviewPrompt, PromptTemplate reconcilePrompt,
                              LensAdditions lensAdditions, ReviewAgents agents) {
            this(reviewId, repo, prId, commit, contextRef, attempt, providerOverride,
                    scmCredential, llmCredential, priorRun, reviewPrompt, reconcilePrompt, lensAdditions, agents, null);
        }

        // 13-arg: lens additions without the agents' settings (the default).
        public GenerateReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                              int attempt, String providerOverride, String scmCredential,
                              String llmCredential, PriorRun priorRun,
                              PromptTemplate reviewPrompt, PromptTemplate reconcilePrompt,
                              LensAdditions lensAdditions) {
            this(reviewId, repo, prId, commit, contextRef, attempt, providerOverride,
                    scmCredential, llmCredential, priorRun, reviewPrompt, reconcilePrompt, lensAdditions, null);
        }

        // 12-arg: prompt overrides without lens additions.
        public GenerateReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                              int attempt, String providerOverride, String scmCredential,
                              String llmCredential, PriorRun priorRun,
                              PromptTemplate reviewPrompt, PromptTemplate reconcilePrompt) {
            this(reviewId, repo, prId, commit, contextRef, attempt, providerOverride,
                    scmCredential, llmCredential, priorRun, reviewPrompt, reconcilePrompt, null);
        }

        // 10-arg: prior-run flow without prompt overrides (built-in defaults).
        public GenerateReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                              int attempt, String providerOverride, String scmCredential,
                              String llmCredential, PriorRun priorRun) {
            this(reviewId, repo, prId, commit, contextRef, attempt, providerOverride,
                    scmCredential, llmCredential, priorRun, null, null);
        }

        // 9-arg: first review, no prior run, built-in default prompts.
        public GenerateReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                              int attempt, String providerOverride, String scmCredential,
                              String llmCredential) {
            this(reviewId, repo, prId, commit, contextRef, attempt, providerOverride,
                    scmCredential, llmCredential, null, null, null);
        }

        /** The same command with other lens additions; every other component carried through (the wither rule). */
        public GenerateReview withLensAdditions(LensAdditions replacement) {
            return new GenerateReview(reviewId, repo, prId, commit, contextRef, attempt, providerOverride,
                    scmCredential, llmCredential, priorRun, reviewPrompt, reconcilePrompt, replacement, agents,
                    reviewRound, claimRound);
        }

        /** The same command with other agent settings; every other component carried through (the wither rule). */
        public GenerateReview withAgents(ReviewAgents replacement) {
            return new GenerateReview(reviewId, repo, prId, commit, contextRef, attempt, providerOverride,
                    scmCredential, llmCredential, priorRun, reviewPrompt, reconcilePrompt, lensAdditions, replacement,
                    reviewRound, claimRound);
        }

        /** The same command in another review round; every other component carried through (the wither rule). */
        public GenerateReview withReviewRound(ReviewRound replacement) {
            return new GenerateReview(reviewId, repo, prId, commit, contextRef, attempt, providerOverride,
                    scmCredential, llmCredential, priorRun, reviewPrompt, reconcilePrompt, lensAdditions, agents,
                    replacement, claimRound);
        }

        /** The same command on the claims of this round (artyomsv/code-spire#783); every other component carried through. */
        public GenerateReview withClaimRound(int replacement) {
            return new GenerateReview(reviewId, repo, prId, commit, contextRef, attempt, providerOverride,
                    scmCredential, llmCredential, priorRun, reviewPrompt, reconcilePrompt, lensAdditions, agents,
                    reviewRound, replacement);
        }
    }

    /**
     * The verify pass on the API path (review quality increment 7c, design §6): one paid call that checks each MINOR or
     * higher finding of {@code result} against the diff lines around it, and drops the ones it cannot confirm. It is
     * its own command, so a {@code GenerateReview}'s ack budget (two calls) is unchanged. Findings ride inline
     * (ADR-011); {@code verdicts} are the review's reconcile verdicts, carried unchanged to the post that follows.
     * {@code run} is the review run that sent it; the answer carries it back, so its charge key and its post belong to
     * that run and no other.
     */
    record VerifyFindings(String reviewId, RepoRef repo, long prId, String commit, int run, ReviewResult result,
                          List<FindingVerdict> verdicts, String scmCredential, String llmCredential)
            implements ActionCommand {

        public VerifyFindings {
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
        }
    }

    /**
     * One separate review agent's paid call (review agents, increment 2, Decision 3), on its own unordered lane,
     * {@code cs.agent-reviews}. {@code agent} names a built-in or repository agent; null is the combined group, the
     * agents that still share one call. {@code run} and {@code agents} let the worker recompute the review's plan and
     * refuse an entry it does not hold; {@code attempt} counts the orchestrator's dispatches (a retryable failure is sent
     * once more). On a re-review {@code priorRun} and the reconcile's {@code verdicts} give the "already reported" list;
     * the reconcile itself ran once, in the lead {@code GenerateReview}. A command still queued at {@code notAfter} makes
     * no call. {@code verdicts} null is none. {@code replayOnly} (absent is false; review of PR #502, H-1) asks only
     * for the answer already stored under the entry's claim: the worker announces it, or does nothing, and never claims
     * or calls the model, so the orchestrator sends it without the spend gate and with no credentials.
     * {@code reviewRound} (round-aware re-review, slice 2) decides whether the agent reads the change since the last
     * reviewed head; null (an orchestrator from before it) reads the whole change, as today.
     */
    record GenerateAgentReview(String reviewId, RepoRef repo, long prId, String commit, int run, String agent,
                               int attempt, String contextRef, ReviewAgents agents, PriorRun priorRun,
                               List<FindingVerdict> verdicts, PromptTemplate reviewPrompt, LensAdditions lensAdditions,
                               Instant notAfter, String scmCredential, String llmCredential, boolean replayOnly,
                               ReviewRound reviewRound)
            implements ActionCommand {

        public GenerateAgentReview {
            agents = agents == null ? ReviewAgents.DEFAULT : agents;
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
        }

        /** Without the review round: the agent reads the whole change. */
        public GenerateAgentReview(String reviewId, RepoRef repo, long prId, String commit, int run, String agent,
                                   int attempt, String contextRef, ReviewAgents agents, PriorRun priorRun,
                                   List<FindingVerdict> verdicts, PromptTemplate reviewPrompt,
                                   LensAdditions lensAdditions, Instant notAfter, String scmCredential,
                                   String llmCredential, boolean replayOnly) {
            this(reviewId, repo, prId, commit, run, agent, attempt, contextRef, agents, priorRun, verdicts,
                    reviewPrompt, lensAdditions, notAfter, scmCredential, llmCredential, replayOnly, null);
        }

        /** This command as a replay-only one: no credentials, so it can pay for nothing. */
        public GenerateAgentReview toReplay() {
            return new GenerateAgentReview(reviewId, repo, prId, commit, run, agent, attempt, contextRef, agents,
                    priorRun, verdicts, reviewPrompt, lensAdditions, notAfter, null, null, true, reviewRound);
        }

        /** The same command in this review round; every other component carried through (the wither rule). */
        public GenerateAgentReview withReviewRound(ReviewRound replacement) {
            return new GenerateAgentReview(reviewId, repo, prId, commit, run, agent, attempt, contextRef, agents,
                    priorRun, verdicts, reviewPrompt, lensAdditions, notAfter, scmCredential, llmCredential,
                    replayOnly, replacement);
        }
    }

    /**
     * Merges a review's stored agent answers into one result (review agents, increment 2, spec §5), in the review
     * worker: no claim and no paid call, so a command sent again recomputes the same result. {@code answered} names the
     * entries that answered, {@code ""} for the combined group; {@code failed} the ones that did not finish. On a
     * re-review {@code priorRun} and the reconcile's {@code verdicts} drive the anchor-collision drop and the scope bound,
     * once on the merged list. Null lists are empty.
     */
    record MergeFindings(String reviewId, RepoRef repo, long prId, String commit, int run, List<String> answered,
                         List<FailedAgent> failed, PriorRun priorRun, List<FindingVerdict> verdicts,
                         String scmCredential, boolean harness, ReviewRound reviewRound, int claimRound) implements ActionCommand {

        public MergeFindings {
            answered = answered == null ? List.of() : List.copyOf(answered);
            failed = failed == null ? List.of() : List.copyOf(failed);
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
        }

        /** A merge of API agent answers (review agents, increment 2); absent on the wire reads the same. */
        public MergeFindings(String reviewId, RepoRef repo, long prId, String commit, int run, List<String> answered,
                             List<FailedAgent> failed, PriorRun priorRun, List<FindingVerdict> verdicts,
                             String scmCredential) {
            this(reviewId, repo, prId, commit, run, answered, failed, priorRun, verdicts, scmCredential, false);
        }

        /** On the claims that every round of the commit shares (an orchestrator from before claim rounds). */
        public MergeFindings(String reviewId, RepoRef repo, long prId, String commit, int run, List<String> answered,
                             List<FailedAgent> failed, PriorRun priorRun, List<FindingVerdict> verdicts,
                             String scmCredential, boolean harness, ReviewRound reviewRound) {
            this(reviewId, repo, prId, commit, run, answered, failed, priorRun, verdicts, scmCredential, harness,
                    reviewRound, 0);
        }

        /** Without the review round (an orchestrator from before rounds; merged as today). */
        public MergeFindings(String reviewId, RepoRef repo, long prId, String commit, int run, List<String> answered,
                             List<FailedAgent> failed, PriorRun priorRun, List<FindingVerdict> verdicts,
                             String scmCredential, boolean harness) {
            this(reviewId, repo, prId, commit, run, answered, failed, priorRun, verdicts, scmCredential, harness, null);
        }

        /**
         * The same merge of a harness review's agent runs (increment 3): the answers are read under the harness keys;
         * every other component carried through (the wither rule).
         */
        public MergeFindings withHarness() {
            return new MergeFindings(reviewId, repo, prId, commit, run, answered, failed, priorRun, verdicts,
                    scmCredential, true, reviewRound, claimRound);
        }

        /** The same merge in another review round; every other component carried through (the wither rule). */
        public MergeFindings withReviewRound(ReviewRound replacement) {
            return new MergeFindings(reviewId, repo, prId, commit, run, answered, failed, priorRun, verdicts,
                    scmCredential, harness, replacement, claimRound);
        }

        /** The same command on the claims of this round (artyomsv/code-spire#783); every other component carried through. */
        public MergeFindings withClaimRound(int replacement) {
            return new MergeFindings(reviewId, repo, prId, commit, run, answered, failed, priorRun, verdicts,
                    scmCredential, harness, reviewRound, replacement);
        }
    }

    /**
     * Findings inline — same ReviewResult as ReviewGenerated (ADR-011). On a follow-up review the
     * verdicts drive thread replies/resolves (ADR-019) and priorSummaryRef is the summary comment
     * to update in place; both empty/null on a first review.
     *
     * <p>{@code assessment} is what the findings say (ADR-047 D4), {@code verdict} what the worker posts,
     * {@code reviewerMayApprove} the repository setting the orchestrator applied: {@code verdict} is
     * always {@code reviewerMayApprove ? assessment : COMMENT}. All three null means "post as before"
     * (D10) — a command recorded before the fields existed, or a forge with no native review.
     *
     * <p>{@code verdictLabels} is the repository's "Verdict labels" setting (V120): when true, after the native
     * review is posted the worker sets one {@code review: } label from {@code assessment}. Null (a command recorded
     * before the field existed) is off.
     */
    record PostComments(String reviewId, RepoRef repo, long prId, String commit,
                        ReviewResult findings, String scmCredential,
                        List<FindingVerdict> verdicts, String priorSummaryRef,
                        int suppressedCount, ReviewVerdict assessment, ReviewVerdict verdict,
                        Boolean reviewerMayApprove, String runToken, Boolean verdictLabels,
                        List<DecidedFinding> declined, int claimRound) implements ActionCommand {

        public PostComments {
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
            declined = declined == null ? List.of() : List.copyOf(declined);
        }

        /**
         * Records from before slice 3: the body lists no declined finding. {@code declined} are the pull request's
         * declined findings, which the posted body names so an approval says what it rests on.
         */
        public PostComments(String reviewId, RepoRef repo, long prId, String commit,
                            ReviewResult findings, String scmCredential,
                            List<FindingVerdict> verdicts, String priorSummaryRef, int suppressedCount,
                            ReviewVerdict assessment, ReviewVerdict verdict, Boolean reviewerMayApprove,
                            String runToken, Boolean verdictLabels) {
            this(reviewId, repo, prId, commit, findings, scmCredential, verdicts, priorSummaryRef,
                    suppressedCount, assessment, verdict, reviewerMayApprove, runToken, verdictLabels, List.of());
        }

        /** On the claims that every round of the commit shares (an orchestrator from before claim rounds). */
        public PostComments(String reviewId, RepoRef repo, long prId, String commit,
                            ReviewResult findings, String scmCredential,
                            List<FindingVerdict> verdicts, String priorSummaryRef, int suppressedCount,
                            ReviewVerdict assessment, ReviewVerdict verdict, Boolean reviewerMayApprove,
                            String runToken, Boolean verdictLabels, List<DecidedFinding> declined) {
            this(reviewId, repo, prId, commit, findings, scmCredential, verdicts, priorSummaryRef,
                    suppressedCount, assessment, verdict, reviewerMayApprove, runToken, verdictLabels, declined, 0);
        }

        /** The pull request's declined findings for the body (slice 3), enumerated once, next to the record. */
        public PostComments withDeclined(List<DecidedFinding> replacement) {
            return new PostComments(reviewId, repo, prId, commit, findings, scmCredential, verdicts,
                    priorSummaryRef, suppressedCount, assessment, verdict, reviewerMayApprove, runToken, verdictLabels,
                    replacement, claimRound);
        }

        public PostComments(String reviewId, RepoRef repo, long prId, String commit,
                            ReviewResult findings, String scmCredential) {
            this(reviewId, repo, prId, commit, findings, scmCredential, List.of(), null, 0, null, null, null, null);
        }

        public PostComments(String reviewId, RepoRef repo, long prId, String commit,
                            ReviewResult findings, String scmCredential,
                            List<FindingVerdict> verdicts, String priorSummaryRef) {
            this(reviewId, repo, prId, commit, findings, scmCredential, verdicts, priorSummaryRef, 0, null, null, null, null);
        }

        /** Call sites and in-flight records from before the verdict fields existed (D10). */
        public PostComments(String reviewId, RepoRef repo, long prId, String commit,
                            ReviewResult findings, String scmCredential,
                            List<FindingVerdict> verdicts, String priorSummaryRef, int suppressedCount) {
            this(reviewId, repo, prId, commit, findings, scmCredential, verdicts, priorSummaryRef,
                    suppressedCount, null, null, null, null);
        }

        /** Records from before the run token existed: the worker posts without a run marker. */
        public PostComments(String reviewId, RepoRef repo, long prId, String commit,
                            ReviewResult findings, String scmCredential,
                            List<FindingVerdict> verdicts, String priorSummaryRef, int suppressedCount,
                            ReviewVerdict assessment, ReviewVerdict verdict, Boolean reviewerMayApprove) {
            this(reviewId, repo, prId, commit, findings, scmCredential, verdicts, priorSummaryRef,
                    suppressedCount, assessment, verdict, reviewerMayApprove, null);
        }

        /** Records from before "Verdict labels" existed (V120): no label is set. */
        public PostComments(String reviewId, RepoRef repo, long prId, String commit,
                            ReviewResult findings, String scmCredential,
                            List<FindingVerdict> verdicts, String priorSummaryRef, int suppressedCount,
                            ReviewVerdict assessment, ReviewVerdict verdict, Boolean reviewerMayApprove,
                            String runToken) {
            this(reviewId, repo, prId, commit, findings, scmCredential, verdicts, priorSummaryRef,
                    suppressedCount, assessment, verdict, reviewerMayApprove, runToken, null);
        }

        /**
         * Same command, carrying how many findings a learned preference hid (P4 / ADR-027). A wither, because a
         * component added to a wire record is silently dropped by every call site that re-lists them (2026-08-28).
         * The contract snapshot sees this record's own components, but not a change a level down inside
         * {@code ReviewResult} ({@code techdebt/spire-contract/3-2}).
         */
        public PostComments withSuppressedCount(int replacement) {
            return new PostComments(reviewId, repo, prId, commit, findings, scmCredential, verdicts,
                    priorSummaryRef, replacement, assessment, verdict, reviewerMayApprove, runToken, verdictLabels, declined, claimRound);
        }

        /** The orchestrator's decision (ADR-047 D4), enumerated once, next to the record. */
        public PostComments withVerdict(ReviewVerdict assessment, ReviewVerdict verdict, boolean reviewerMayApprove) {
            return new PostComments(reviewId, repo, prId, commit, findings, scmCredential, verdicts,
                    priorSummaryRef, suppressedCount, assessment, verdict, reviewerMayApprove, runToken, verdictLabels, declined, claimRound);
        }

        /**
         * The run this command belongs to. The worker marks the native review it posts with it, so a
         * redelivery of the same run finds its own half-posted review and a re-run on the same head
         * (which clears the worker's claims) does not reuse the earlier run's review. Opaque, not a
         * number: a retry continues a run, a re-run and a new head start one.
         */
        public PostComments withRunToken(String runToken) {
            return new PostComments(reviewId, repo, prId, commit, findings, scmCredential, verdicts,
                    priorSummaryRef, suppressedCount, assessment, verdict, reviewerMayApprove, runToken, verdictLabels, declined, claimRound);
        }

        /** The repository's "Verdict labels" setting (V120), enumerated once, next to the record. */
        public PostComments withVerdictLabels(boolean replacement) {
            return new PostComments(reviewId, repo, prId, commit, findings, scmCredential, verdicts,
                    priorSummaryRef, suppressedCount, assessment, verdict, reviewerMayApprove, runToken, replacement, declined, claimRound);
        }

        /**
         * The same post with another forge credential: the orchestrator keeps a post with none, and a retry of the post
         * sends it again with the credential packed at that time. Every other component carried through (the wither rule).
         */
        public PostComments withScmCredential(String replacement) {
            return new PostComments(reviewId, repo, prId, commit, findings, replacement, verdicts,
                    priorSummaryRef, suppressedCount, assessment, verdict, reviewerMayApprove, runToken, verdictLabels,
                    declined, claimRound);
        }

        /** The same command on the claims of this round (artyomsv/code-spire#783); every other component carried through. */
        public PostComments withClaimRound(int replacement) {
            return new PostComments(reviewId, repo, prId, commit, findings, scmCredential, verdicts,
                    priorSummaryRef, suppressedCount, assessment, verdict, reviewerMayApprove, runToken, verdictLabels,
                    declined, replacement);
        }
    }

    /**
     * Worker fetches thread history from the SCM on demand — no blob (CONTRACT §5).
     * Carries the triggering comment id (for a per-question idempotency claim) and the brokered,
     * encrypted SCM + LLM credentials (ADR-015/ADR-018) — without them the worker would use the stub
     * adapters. The credential fields override the {@link ActionCommand} defaults.
     */
    /**
     * {@code otherFindings} are the review's other open findings, each already owning its own thread.
     * The reply prompt lists them as off-limits: the diff shows every defect in the file, so without
     * this the model cannot tell which are already under discussion elsewhere and answers a narrow
     * question with a survey of the whole file. The REVIEW command has always carried the equivalent
     * exclusion list via {@link PriorRun}; this one did not.
     *
     * <p>{@code replyAuthor} is who wrote the triggering comment: the worker opens the answer with the forge's own
     * mention of them, so they are notified. Null on a command from before it existed: the answer has no mention.
     */
    record AnswerFollowUp(String reviewId, RepoRef repo, long prId, ThreadRef threadRef,
                          String triggeringCommentId, String question,
                          String scmCredential, String llmCredential, boolean mentioned,
                          int maxAttempts, long backoffBaseMs, double backoffFactor,
                          PromptTemplate followUpPrompt,
                          List<PriorFinding> otherFindings, Author replyAuthor) implements ActionCommand {

        public AnswerFollowUp {
            otherFindings = otherFindings == null ? List.of() : List.copyOf(otherFindings);
        }

        // 14-arg: no reply author (kept for call sites that have none; the answer then has no mention).
        public AnswerFollowUp(String reviewId, RepoRef repo, long prId, ThreadRef threadRef,
                              String triggeringCommentId, String question,
                              String scmCredential, String llmCredential, boolean mentioned,
                              int maxAttempts, long backoffBaseMs, double backoffFactor,
                              PromptTemplate followUpPrompt, List<PriorFinding> otherFindings) {
            this(reviewId, repo, prId, threadRef, triggeringCommentId, question, scmCredential,
                    llmCredential, mentioned, maxAttempts, backoffBaseMs, backoffFactor,
                    followUpPrompt, otherFindings, null);
        }

        // 13-arg: prompt override, no other-findings list (kept for call sites that have none).
        public AnswerFollowUp(String reviewId, RepoRef repo, long prId, ThreadRef threadRef,
                              String triggeringCommentId, String question,
                              String scmCredential, String llmCredential, boolean mentioned,
                              int maxAttempts, long backoffBaseMs, double backoffFactor,
                              PromptTemplate followUpPrompt) {
            this(reviewId, repo, prId, threadRef, triggeringCommentId, question, scmCredential,
                    llmCredential, mentioned, maxAttempts, backoffBaseMs, backoffFactor,
                    followUpPrompt, List.of(), null);
        }

        // Without a prompt override — the worker uses the built-in default follow-up prompt.
        public AnswerFollowUp(String reviewId, RepoRef repo, long prId, ThreadRef threadRef,
                              String triggeringCommentId, String question,
                              String scmCredential, String llmCredential, boolean mentioned,
                              int maxAttempts, long backoffBaseMs, double backoffFactor) {
            this(reviewId, repo, prId, threadRef, triggeringCommentId, question,
                    scmCredential, llmCredential, mentioned, maxAttempts, backoffBaseMs, backoffFactor,
                    null, List.of(), null);
        }
    }

    /**
     * The bot has used up its per-thread turns and is handing the thread back to the team — post a
     * one-off notice saying so, then stay quiet (spec §8).
     *
     * <p>Without this the cap was invisible outside the dashboard: the bot simply stopped replying,
     * which reads exactly like a lost webhook or a crash to the person waiting in the thread. Silence
     * is not a hand-off.
     *
     * <p>Carries no LLM credential — the notice is fixed text, so reaching the cap costs nothing and
     * always says the same thing. {@code threadRef} is the conversation ROOT, which is also the
     * idempotency slot: the notice posts once per thread however many further replies arrive.
     */
    record NotifyTurnCap(String reviewId, RepoRef repo, long prId, ThreadRef threadRef,
                         int turnCap, String scmCredential) implements ActionCommand {
    }

    /**
     * Tell a human that this review is archived and no further reviews will run for the pull request.
     *
     * <p>Carries no LLM credential — the notice is fixed text, so retiring a PR costs no tokens.
     * {@code threadRef} is null for a top-level PR comment and non-null to reply inside a thread, so
     * the notice appears where the event that triggered it arrived.
     */
    record NotifyArchived(String reviewId, RepoRef repo, long prId, ThreadRef threadRef,
                          String scmCredential) implements ActionCommand {
    }

    /**
     * Review waits for CI with Verdict labels on: run {@code round} on {@code commit} was skipped on failed checks. The
     * worker labels {@code review: ci-failed} only while the head is exactly {@code commit}, once per run (a receipt
     * under {@link #RECEIPT_PREFIX} that a dashboard Re-run keeps), and answers {@code ChecksFailedLabelled}.
     */
    record LabelChecksFailed(String reviewId, RepoRef repo, long prId, String commit, int round, String scmCredential)
            implements ActionCommand {
        public static final String RECEIPT_PREFIX = "LABEL_CI_FAILED#";
    }

    /**
     * Confirm in-thread that a {@code /finding} was filed, naming the severity and anchor it was filed at.
     *
     * <p>Carries no LLM credential — the notice is fixed text, so filing a finding costs no tokens,
     * exactly as the turn-cap and archived notices do.
     *
     * <p>{@code threadRef} is the conversation ROOT, so the confirmation lands in the discussion the
     * human was having rather than under whichever reply happened to carry the command.
     * {@code triggeringCommentId} is the comment that carried it: the worker's idempotency claim,
     * so a redelivered command posts one confirmation and not two.
     */
    record ConfirmFinding(String reviewId, RepoRef repo, long prId, ThreadRef threadRef,
                          String triggeringCommentId, Severity severity, String path, int line,
                          String scmCredential) implements ActionCommand {
    }

    /**
     * Tell a human that a {@code /finding} could not be filed: a thread existed to reply into, but
     * nothing — the event, the stored thread row, neither — carried a line to anchor it to.
     *
     * <p>Carries no LLM credential — the notice is fixed text ({@link ConversationFindingRefusal}),
     * so a misused command costs no tokens, exactly as the turn-cap and archived notices do.
     *
     * <p>Only ever emitted when there IS somewhere to reply. A {@code /finding} with no thread at all
     * has nowhere to post and is refused on the timeline alone — the distinction this project has
     * learned the hard way matters, having twice shipped a silence that a human read as a lost
     * webhook.
     */
    record RefuseFinding(String reviewId, RepoRef repo, long prId, ThreadRef threadRef,
                         String scmCredential) implements ActionCommand {
    }

    /**
     * Prepare a harness review (harness reviews, step 6): the worker loads the assembled context and, for a
     * {@code RECONCILE}, numbers the prior open findings, then answers with {@code HarnessReviewPrepared}.
     * {@code RECONCILE} holds exactly when there are prior findings to judge. Its {@code toString} prints neither the
     * credential nor a finding's text. {@code maxRepoAgents} is the repository agent cap (Settings → General, review
     * agents increment 2); null (an older orchestrator) is {@link ReviewAgents#DEFAULT_MAX_REPO_AGENTS}.
     *
     * <p>Review agents, increment 3: {@code agents} is the review's depth and cap from an orchestrator that can hold
     * separate harness runs ({@code separateRuns}); null (an older orchestrator) never fans out. {@code entry} names the
     * one agent run this prepare is for; null is the planning prepare, or today's single run.
     */
    record PrepareHarnessReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                                String scmCredential, PriorRun priorRun, int round,
                                ReviewRunBinding.Kind kind, Integer maxRepoAgents, ReviewAgents agents,
                                HarnessAgentEntry entry) implements ActionCommand {

        /** Without the agent cap: the default four. */
        public PrepareHarnessReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                                    String scmCredential, PriorRun priorRun, int round, ReviewRunBinding.Kind kind) {
            this(reviewId, repo, prId, commit, contextRef, scmCredential, priorRun, round, kind, null, null, null);
        }

        /** With the agent cap only: no separate runs, today's single run. */
        public PrepareHarnessReview(String reviewId, RepoRef repo, long prId, String commit, String contextRef,
                                    String scmCredential, PriorRun priorRun, int round, ReviewRunBinding.Kind kind,
                                    Integer maxRepoAgents) {
            this(reviewId, repo, prId, commit, contextRef, scmCredential, priorRun, round, kind, maxRepoAgents, null,
                    null);
        }

        /** The repository agent cap: the agents' when sent, else the bare cap, else the default four. */
        public int maxRepoAgentsOrDefault() {
            if (agents != null) {
                return agents.maxRepoAgents();
            }
            return maxRepoAgents == null ? ReviewAgents.DEFAULT_MAX_REPO_AGENTS : maxRepoAgents;
        }

        /** The same command with another agent cap; every other component carried through (the wither rule). */
        public PrepareHarnessReview withMaxRepoAgents(Integer cap) {
            return new PrepareHarnessReview(reviewId, repo, prId, commit, contextRef, scmCredential, priorRun, round,
                    kind, cap, agents, entry);
        }

        /** The same command with the review's agent settings; every other component carried through. */
        public PrepareHarnessReview withAgents(ReviewAgents replacement) {
            return new PrepareHarnessReview(reviewId, repo, prId, commit, contextRef, scmCredential, priorRun, round,
                    kind, maxRepoAgents, replacement, entry);
        }

        /** The same command for one agent entry; every other component carried through. */
        public PrepareHarnessReview withEntry(HarnessAgentEntry replacement) {
            return new PrepareHarnessReview(reviewId, repo, prId, commit, contextRef, scmCredential, priorRun, round,
                    kind, maxRepoAgents, agents, replacement);
        }

        public PrepareHarnessReview {
            java.util.Objects.requireNonNull(kind, "A harness review names its kind");
            if (kind == ReviewRunBinding.Kind.FOLLOWUP) {
                throw new IllegalArgumentException("A reply is not a harness review; it is a PrepareHarnessReply");
            }
            if (round < 1) throw new IllegalArgumentException("A harness review names its round from 1, not " + round);
            boolean hasPriorFindings = priorRun != null && !priorRun.findings().isEmpty();
            // A separate agent's run (review agents, increment 3) is a REVIEW that lists the prior findings as already
            // reported; only the lead run judges them.
            boolean separateAgent = entry != null && !entry.leadEntry();
            if (separateAgent && kind != ReviewRunBinding.Kind.REVIEW) {
                throw new IllegalArgumentException("A separate agent's run is a REVIEW, not " + kind);
            }
            if (!separateAgent && (kind == ReviewRunBinding.Kind.RECONCILE) != hasPriorFindings) {
                throw new IllegalArgumentException("A RECONCILE needs prior findings and a REVIEW judges none, not "
                        + kind + " with " + (priorRun == null ? 0 : priorRun.findings().size()) + " prior findings");
            }
        }

        @Override
        public String toString() {
            return "PrepareHarnessReview[reviewId=" + reviewId + ", repo=" + repo + ", prId=" + prId
                    + ", commit=" + commit + ", contextRef=" + contextRef
                    + ", scmCredential=" + ActionCommand.redacted(scmCredential)
                    + ", priorRun=" + (priorRun == null ? "null" : "<" + priorRun.findings().size() + " findings>")
                    + ", round=" + round + ", kind=" + kind + ", maxRepoAgents=" + maxRepoAgents
                    + ", agents=" + agents + ", entry=" + entry + "]";
        }
    }

    /**
     * Finish a harness review: the worker parses the agent's answer into findings and, for a {@code RECONCILE},
     * verdicts, then answers with {@code HarnessReviewGenerated}. A null {@code answerText} means the answer was
     * over the cap. Its {@code toString} prints the answer's length and never the answer or the credential.
     * {@code entry} (review agents, increment 3) names the agent run this answer is for; null is today's single run.
     */
    record FinishHarnessReview(String reviewId, RepoRef repo, long prId, String commit, int round,
                               ReviewRunBinding.Kind kind, String answerText, ModelUsage usage,
                               String scmCredential, HarnessAgentEntry entry, ReviewRound reviewRound)
            implements ActionCommand {
        public FinishHarnessReview {
            java.util.Objects.requireNonNull(kind, "A harness review names its kind");
            if (round < 1) throw new IllegalArgumentException("A harness review names its round from 1, not " + round);
        }

        /** Today's single run: no agent entry. */
        public FinishHarnessReview(String reviewId, RepoRef repo, long prId, String commit, int round,
                                   ReviewRunBinding.Kind kind, String answerText, ModelUsage usage,
                                   String scmCredential) {
            this(reviewId, repo, prId, commit, round, kind, answerText, usage, scmCredential, null);
        }

        /** Without the review round (an orchestrator from before rounds; finished as today). */
        public FinishHarnessReview(String reviewId, RepoRef repo, long prId, String commit, int round,
                                   ReviewRunBinding.Kind kind, String answerText, ModelUsage usage,
                                   String scmCredential, HarnessAgentEntry entry) {
            this(reviewId, repo, prId, commit, round, kind, answerText, usage, scmCredential, entry, null);
        }

        /** The same command for one agent entry; every other component carried through (the wither rule). */
        public FinishHarnessReview withEntry(HarnessAgentEntry replacement) {
            return new FinishHarnessReview(reviewId, repo, prId, commit, round, kind, answerText, usage, scmCredential,
                    replacement, reviewRound);
        }

        /** The same command in another review round; every other component carried through (the wither rule). */
        public FinishHarnessReview withReviewRound(ReviewRound replacement) {
            return new FinishHarnessReview(reviewId, repo, prId, commit, round, kind, answerText, usage, scmCredential,
                    entry, replacement);
        }

        @Override
        public String toString() {
            return "FinishHarnessReview[reviewId=" + reviewId + ", repo=" + repo + ", prId=" + prId
                    + ", commit=" + commit + ", round=" + round + ", kind=" + kind
                    + ", answerText=" + (answerText == null ? "null" : "<" + answerText.length() + " chars>")
                    + ", usage=" + usage + ", scmCredential=" + ActionCommand.redacted(scmCredential)
                    + ", entry=" + entry + ", reviewRound=" + reviewRound + "]";
        }
    }

    /**
     * Prepare a reply on a harness (harness reviews, step 7): the worker fetches the thread, applies the "smart 1:1"
     * rule, claims {@code followup:<triggeringCommentId>}, reads the pull request's head and answers with
     * {@code HarnessReplyPrepared}. {@code round} is the review's round when the reply was decided; a reply run is not
     * cancelled by a later round. {@code replyAuthor} is who wrote the triggering comment, whom the posted answer
     * mentions; null means no mention. Its {@code toString} prints counts, never the credential or a finding's text.
     */
    record PrepareHarnessReply(String reviewId, RepoRef repo, long prId, ThreadRef threadRef,
                               String triggeringCommentId, String scmCredential, boolean mentioned, int round,
                               List<PriorFinding> otherFindings, ReplyRetry retry, Author replyAuthor)
            implements ActionCommand {
        public PrepareHarnessReply {
            // Half of the claim key and of the charge identity: without it turn 2 reads as turn 1's redelivery.
            if (triggeringCommentId == null || triggeringCommentId.isBlank()) {
                throw new IllegalArgumentException("A harness reply names the comment it answers");
            }
            java.util.Objects.requireNonNull(threadRef, "A harness reply names its thread");
            java.util.Objects.requireNonNull(retry, "A harness reply names its retry policy");
            if (round < 1) throw new IllegalArgumentException("A harness reply names its round from 1, not " + round);
            otherFindings = otherFindings == null ? List.of() : List.copyOf(otherFindings);
        }

        @Override
        public String toString() {
            return "PrepareHarnessReply[reviewId=" + reviewId + ", repo=" + repo + ", prId=" + prId
                    + ", threadRef=" + threadRef + ", triggeringCommentId=" + triggeringCommentId
                    + ", scmCredential=" + ActionCommand.redacted(scmCredential) + ", mentioned=" + mentioned
                    + ", round=" + round + ", otherFindings=<" + otherFindings.size() + " findings>"
                    + ", retry=" + retry
                    + ", replyAuthor=" + (replyAuthor == null ? "null" : replyAuthor.username()) + "]";
        }
    }

    /**
     * Post a harness reply's answer in its thread (harness reviews, step 7): post-only, no model call. The worker claims
     * the same {@code followup:<triggeringCommentId>} key, so a redelivery posts nothing. Its {@code toString} prints
     * the answer's length and never the answer or the credential.
     */
    record PostHarnessReply(String reviewId, RepoRef repo, long prId, ThreadRef threadRef, String triggeringCommentId,
                            String answerText, String scmCredential, ReplyRetry retry) implements ActionCommand {
        public PostHarnessReply {
            if (answerText == null || answerText.isBlank()) {
                throw new IllegalArgumentException("A harness reply posts an answer; an empty one is a failed reply");
            }
            if (triggeringCommentId == null || triggeringCommentId.isBlank()) {
                throw new IllegalArgumentException("A harness reply names the comment it answers");
            }
            java.util.Objects.requireNonNull(threadRef, "A harness reply names its thread");
            java.util.Objects.requireNonNull(retry, "A harness reply names its retry policy");
        }

        @Override
        public String toString() {
            return "PostHarnessReply[reviewId=" + reviewId + ", repo=" + repo + ", prId=" + prId
                    + ", threadRef=" + threadRef + ", triggeringCommentId=" + triggeringCommentId
                    + ", answerText=<" + answerText.length() + " chars>"
                    + ", scmCredential=" + ActionCommand.redacted(scmCredential) + ", retry=" + retry + "]";
        }
    }

    /** How a harness message prints a credential: whether it has one, never what it is. */
    private static String redacted(String secret) {
        return secret == null ? "null" : "***";
    }
}
