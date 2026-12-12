package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.ArchivedNotified;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ContextAssembled;
import dev.codespire.contract.event.IntegrationEvent.DiffFetched;
import dev.codespire.contract.event.IntegrationEvent.FindingConfirmed;
import dev.codespire.contract.event.IntegrationEvent.FindingRefused;
import dev.codespire.contract.event.IntegrationEvent.FindingsVerified;
import dev.codespire.contract.event.IntegrationEvent.FollowUpDeclined;
import dev.codespire.contract.event.IntegrationEvent.FollowUpGenerated;
import dev.codespire.contract.event.IntegrationEvent.FollowUpPosted;
import dev.codespire.contract.event.IntegrationEvent.HarnessReplyPrepared;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewFailed;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.event.IntegrationEvent.TurnCapNotified;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.readmodel.EventLine;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.HarnessReviewStart;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.jboss.logging.Logger;
import org.jboss.logging.MDC;

import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Reacts to worker results (cs.results): issues the next Action command and the matching Record command (CONTRACT §5).
 *
 * <p>Post-split home of the ADR-013 stale-run guard: the orchestrator owns the aggregate, so results belonging to a
 * superseded/cancelled run are dropped HERE, before the next (possibly expensive) command is ever emitted. The worker
 * keeps only the PR-head re-check for its own visible actions.
 */
@ApplicationScoped
public class ResultSaga {

    private static final Logger LOG = Logger.getLogger(ResultSaga.class);

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    TimelineBroadcaster timeline;

    @Inject
    CommandsEmitter commands;

    @Inject
    ReviewProjection projection;

    /** The "reviewer may approve" setting and the reviewer identity the verdict decision reads (ADR-047). */
    @Inject
    dev.codespire.orchestrator.repository.RepositoryRegistry repositories;

    @Inject
    dev.codespire.orchestrator.repository.RepositoryAccounts repositoryAccounts;

    /** Why the posted review's verdict label failed (V120), for the attention row. */
    @Inject
    dev.codespire.orchestrator.attention.LabelFailures labelFailures;
    @Inject dev.codespire.orchestrator.review.checks.ChecksWaitStore checksWaits; // a review started before CI finished
    @Inject dev.codespire.orchestrator.review.checks.ChecksFailedLabelOutcomes checksFailedLabels; // a skip's label (V121)

    @Inject dev.codespire.orchestrator.readmodel.FindingProjection findings;
    @Inject dev.codespire.orchestrator.memory.PreferenceFilter preferenceFilter;
    @Inject dev.codespire.orchestrator.readmodel.ReviewThreadView threads;

    @Inject
    dev.codespire.orchestrator.provider.WorkerCredentials workerCredentials;

    @Inject
    dev.codespire.orchestrator.provider.ReviewProviderResolver providers;

    @Inject
    dev.codespire.orchestrator.provider.ProviderRegistry providerRegistry;

    @Inject
    dev.codespire.orchestrator.llm.WorkerLlmCredentials workerLlmCredentials;

    @Inject
    dev.codespire.orchestrator.llm.LlmModelRegistry llmModels;

    /** Which run of a review a charge belongs to — a re-run spends again on the same commit. */
    @Inject
    dev.codespire.orchestrator.llm.ReviewRuns runs;

    @Inject
    dev.codespire.orchestrator.context.WorkerContextCredentials workerContextCredentials;

    @Inject
    dev.codespire.orchestrator.prompt.WorkerPromptTemplates promptTemplates;

    /** Max repository agents per review (Settings → General), read for every GenerateReview (agents increment 2). */
    @Inject
    dev.codespire.orchestrator.settings.ReviewMaxAgents maxAgents;

    /** The deployment's round limit (round-aware re-review slice 4); null in a hand-built test saga: no limit. */
    @Inject
    dev.codespire.orchestrator.settings.ReviewRoundLimit roundLimit;

    /** Whether the round limit holds the pull request (slice 4); null in a hand-built test saga. */
    @Inject
    dev.codespire.orchestrator.readmodel.ReviewRoundState roundState;
    @Inject dev.codespire.orchestrator.review.agents.ReviewAgentSettings agentSettings; // the depth (V130)
    @Inject AgentResults agentResults; // separate agents' fan-out (review agents 2b); a CDI cycle, as harness results

    /** Max pipeline runs before a retryable failure fails terminally (C8), read on each failure (no restart). */
    @Inject
    dev.codespire.orchestrator.policy.ReviewPolicy reviewPolicy;

    /** The diff-size cap (Task 5) — read fresh from Settings on every DiffFetched, same posture as
     *  {@code reviewPolicy}, so a changed limit takes effect without a restart. Unset means unlimited. */
    @Inject
    dev.codespire.orchestrator.caps.CapPolicy capPolicy;

    /** The spend/call cap (Task 6), shared with {@link ConversationSaga}'s follow-up gate so the two cannot drift. */
    @Inject
    dev.codespire.orchestrator.caps.SpendGate spendGate;

    /** An API review's result while its verify call runs (7c): the answer or the deadline sweep posts it, never both. */
    @Inject
    VerifyPendingStore verifyPending;

    /**
     * How long a verify call may take before the review is posted unverified (7c). Above the worker's LLM timeout
     * (600 s) and its command ack age, so only a lost command or answer reaches it.
     */
    @ConfigProperty(name = "spire.review.verify-deadline-seconds", defaultValue = "1800")
    long verifyDeadlineSeconds;

    /**
     * How long a won post may take before the sweep posts it again (7c): a crash or a failed send between the claim and
     * the send leaves the obligation, and it is posted again after this lease. The post is idempotent downstream.
     */
    static final long VERIFY_POST_LEASE_SECONDS = 120;

    /** Which links a review loads: all on a same-repository pull request, trusted authors' on a fork (steps 8, 8b). */
    @Inject
    ContextLinks contextLinks;

    /** Whether a review runs on the repository's harness (harness reviews, steps 5 and 6). */
    @Inject
    HarnessReviewStart harnessStart;

    /** Dispatches a prepared harness review's run (harness reviews, step 6). */
    @Inject
    dev.codespire.orchestrator.review.run.HarnessReviewLaunch harnessLaunch;

    /**
     * Applies a finished harness answer (harness reviews, step 6). A CDI cycle with client proxies on
     * both sides, as {@code HarnessReviewResults}'s own injection of this saga already is.
     */
    @Inject
    dev.codespire.orchestrator.review.run.HarnessReviewResults harnessResults;

    /** Dispatches a prepared reply's run (harness reviews, step 7). */
    @Inject
    dev.codespire.orchestrator.review.run.HarnessReplyLaunch harnessReplies;

    /** A reply that ended without a model's answer: declined by the worker, or capped (production PR #456). */
    @Inject
    FollowUpEndings followUpEndings;
    @Inject ClosedPullRequestDrops closedDrops; // a dropped launch, and a closed pull request's end (spired.dev #468)

    /** The phase a harness review's refusal and failure are recorded under. */
    public static final String HARNESS_PHASE = "harness-review";

    /** What a dropped harness outcome is called on the timeline. */
    private static final String HARNESS_OUTCOME = "HarnessReview";

    int maxAttempts() {
        return reviewPolicy.maxAttempts();
    }

    /**
     * A harness review run's outcome (harness reviews, step 5): a {@code ReviewGenerated} or a {@code ReviewFailed}
     * built from the run's result, taken through the same outcome path as a worker's, never charged again:
     * {@code ReviewRunCharges} charged the run under the review's call slot.
     *
     * <p>It arrives from the run-results consumer, not this saga's per-review ordered one, so both outcomes pass the
     * stale-run guard here, a failure included (docs/UNVERIFIED.md, first reviews on a harness). The caller holds the
     * review's {@code ReviewRoundLock} and has checked the round: the commit guard cannot tell a forced re-run's round
     * from the one before it, and the round lock does (review of PR #368, code-quality/H-1). Nothing reached from here
     * may take that lock.
     */
    public void acceptHarnessOutcome(IntegrationEvent outcome) {
        if (!(outcome instanceof ReviewGenerated) && !(outcome instanceof ReviewFailed)) {
            throw new IllegalArgumentException("A harness review outcome is a ReviewGenerated or a ReviewFailed, not "
                    + outcome.getClass().getSimpleName());
        }
        MDC.put("reviewId", reviewIdOf(outcome));
        try {
            switch (outcome) {
                case ReviewGenerated e -> ifCurrentRun(e.reviewId(), e.commit(), HARNESS_OUTCOME, () -> onReviewGenerated(e));
                case ReviewFailed e -> ifCurrentRun(e.reviewId(), e.commit(), HARNESS_OUTCOME, () -> onReviewFailed(e));
                default -> LOG.debugf("No harness outcome for %s", outcome.getClass().getSimpleName());
            }
        } finally {
            MDC.remove("reviewId");
        }
    }

    /**
     * A harness review run the run worker refused to start (an unproxied fork): the review is refused with the
     * attention row, as a start's refusal is, never retried as a failure. Same guards as {@link #acceptHarnessOutcome}.
     */
    /**
     * The round of the review being made now (round-aware re-review), read from this saga's own collaborators; null
     * when it cannot be read, and the review then keeps today's rule. Public: the harness and agent results put it on
     * their commands too.
     */
    public dev.codespire.contract.review.ReviewRound reviewRoundOf(String reviewId) {
        return new ReviewRounds(runs, projection, repositories).limitedBy(roundLimit).of(reviewId).orElse(null);
    }

    public void acceptHarnessRefusal(String reviewId, String commit, HarnessReviewStart.Refused refused) {
        MDC.put("reviewId", reviewId);
        try {
            ifCurrentRun(reviewId, commit, HARNESS_OUTCOME, () -> refuseHarness(reviewId, commit, refused));
        } finally {
            MDC.remove("reviewId");
        }
    }

    @Incoming("results-in")
    @Blocking // ordered (default): per-partition = per-review sequencing (CONTRACT §9, finding H3)
    public void on(IntegrationEvent event) {
        if (event == null) {
            return; // poison record already logged by the deserializer
        }
        // MDC (observability rule): the handler is @Blocking-synchronous, so
        // put/remove happen on the same worker thread.
        MDC.put("reviewId", reviewIdOf(event));
        try {
            handle(event);
        } finally {
            MDC.remove("reviewId");
        }
    }

    private void handle(IntegrationEvent event) {
        timeline.record("result", event.getClass().getSimpleName(), reviewIdOf(event), "");
        switch (event) {
            // repo/prId are derived from the reviewId itself — no in-memory
            // registry, nothing lost on restart or scale-out (finding H2).
            case DiffFetched e -> ifCurrentRun(e.reviewId(), e.commit(), "DiffFetched", () -> {
                // Task 5: refuse before the context fan-out ever runs — per-issue API calls, a bounded
                // 20s wait and an encrypted blob write, all otherwise spent on a diff we will not review.
                // The diff statistics live only on THIS event (ContextAssembled carries none of them),
                // which is why the gate has to sit here rather than at the pre-spend check.
                CapRefusal diffSize = diffSizeDecision(e);
                if (diffSize.refused()) {
                    refuse(e.reviewId(), e.commit(), "FetchDiff", ReviewProjection.STAGE_DIFF, diffSize);
                    return;
                }
                projection.appendEvent(e.reviewId(), "result", "DiffFetched", e.changedFiles() + " files");
                // Kept for the harness launch, which scales the run's wall clock with it (review quality 6c).
                projection.setDiffSize(e.reviewId(), e.commit(), e.sizeBytes(), e.truncated());
                projection.updateStage(e.reviewId(), ReviewProjection.STAGE_CONTEXT);
                // Pack every enabled context credential (Jira + Confluence) — null when none is configured,
                // in which case the worker assembles an empty context (the review still runs).
                String workspace = ReviewIds.parse(e.reviewId()).repo().workspace();
                String contextCred = workerContextCredentials.packAll(workspace).orElse(null);
                // Which platform this review runs on, from the same resolver the credential path and
                // the conversation saga use — one answer to "which SCM is this review on". Null when
                // unresolvable, which makes repo-relative context providers decline rather than guess.
                ScmType scmType = providers.resolveForReview(e.reviewId())
                        .flatMap(p -> ScmType.fromProviderType(p.type()))
                        .orElse(null);
                commands.emit(new ActionCommand.GatherContext(
                        e.reviewId(), ReviewIds.parse(e.reviewId()).repo(), e.prId(), e.commit(),
                        contextLinks.toGather(e), contextCred, scmType,
                        // Already read at diff-fetch, from the PR's target branch — the aggregator
                        // holds no SCM credential and so cannot fetch it itself.
                        e.repoRules(), e.codeReferences()).withRuleFiles(e.ruleFiles())
                        // The CI state and scanning alerts, read at diff-fetch with the SCM credential (6a).
                        .withCiContext(e.ciContext()));
            });
            case ContextAssembled e -> ifCurrentRun(e.reviewId(), e.commit(), "ContextAssembled", () -> {
                projection.appendEvent(e.reviewId(), "result", "ContextAssembled", "context assembled");
                projection.updateStage(e.reviewId(), ReviewProjection.STAGE_REVIEW);
                // A new round clears the last round's refusal, so a re-run no longer refused drops its attention row.
                projection.setHarnessRefusal(e.reviewId(), null);
                if (applyHarnessDecision(e.reviewId(), e.commit(), harnessStart.start(e))) {
                    return;
                }
                // GenerateReview also needs the LLM credential (ADR-018): resolve the provider the
                // review's repository names, else the global default, and pack it encrypted. The resolve
                // also answers whether the model can be priced — the pre-spend guard, which arrives with
                // the credential so it cannot be skipped here.
                DefaultLlm llm = workerLlmCredentials.resolveForReview(e.reviewId());
                if (!llm.isSpendable()) {
                    skipUnspendable(e.reviewId(), "GenerateReview", llm);
                    return;
                }
                // Task 6: the pre-spend gate, right beside priceability — both answer the same question
                // ("may this paid call be made"), so a reader should find every reason it was refused in
                // one place rather than half of them here and half in ConversationSaga.
                dev.codespire.orchestrator.caps.SpendGate.Decision spendDecision = spendGate.decide();
                if (spendDecision.refused()) {
                    refuse(e.reviewId(), e.commit(), "GenerateReview", ReviewProjection.STAGE_REVIEW,
                            spendDecision.refusal());
                    return;
                }
                PriorRun prior = projection.priorRunFor(e.reviewId()).orElse(null);
                dev.codespire.contract.scm.RepoRef repo = ReviewIds.parse(e.reviewId()).repo();
                dev.codespire.orchestrator.prompt.WorkerPromptTemplates.CommandPrompts prompts =
                        promptTemplates.forReviewCommand(repo);
                emitWithCredential(e.reviewId(), "GenerateReview", scmCred -> new ActionCommand.GenerateReview(
                        e.reviewId(), repo, e.prId(), e.commit(), e.contextRef(), 1, null, scmCred, llm.packed(),
                        prior, prompts.review(), prompts.reconcile(), prompts.lensAdditions())
                        // The repository's depth (V130); a missing repository reviews in Economy.
                        .withAgents(new ReviewAgents(runs.currentRun(e.reviewId()), projection.repositoryIdOf(e.reviewId())
                                .map(id -> agentSettings.of(id).depth()).orElse(ReviewDepth.DEFAULT), maxAgents.current())
                                .withSeparateRuns()) // this orchestrator holds a fan-out (review of PR #502, H-3)
                        .withReviewRound(reviewRoundOf(e.reviewId()))); // round-aware re-review; null keeps today's rule
            });
            case ReviewGenerated e -> {
                // OUTSIDE the staleness guard, and first — the same shape FollowUpGenerated has always
                // had. The worker's PR-head re-check runs BEFORE the paid call, so a commit pushed (or
                // the PR closed) while that call is in flight cannot un-spend it; charging inside
                // ifCurrentRun discarded a real charge, which stopped being an under-reported cost card
                // the moment the ledger became an enforcement input — push-then-push in a loop then buys
                // uncounted paid calls without bound. Safe against redelivery with no new mechanism:
                // recordCharges is INSERT ... ON CONFLICT (call_ref, token_type) DO NOTHING, and a
                // superseded run's call_ref differs from the new run's because CallRefs.reviewSlot keys
                // on the commit. Everything AFTER this still belongs to the current run only.
                chargeGeneratedCalls(e);
                // Review quality 7c: an API review's findings are verified before they are posted. A harness review
                // never comes this way (acceptHarnessOutcome); its run checks its own findings (7b).
                ifCurrentRun(e.reviewId(), e.commit(), "ReviewGenerated", () -> verifyThenPost(e));
            }
            case FindingsVerified e -> {
                // Charged first and outside the staleness guard, for the reason ReviewGenerated's charge is.
                chargeVerifyCall(e);
                ifCurrentRun(e.reviewId(), e.commit(), "FindingsVerified", () -> {
                    if (e.run() != runs.currentRun(e.reviewId())) {
                        // A re-run on the same commit: the earlier run's answer is charged above, never posted.
                        timeline.record("result", "dropped:FindingsVerified", e.reviewId(), "an earlier run's answer");
                        return;
                    }
                    ReviewGenerated verified = e.asGenerated();
                    if (!verifyPending.claimForAnswer(verified, e.run(),
                            java.time.Instant.now().plusSeconds(VERIFY_POST_LEASE_SECONDS))) {
                        // The deadline won (posted unverified, or being posted), or this answer's post already ended.
                        timeline.record("result", "dropped:FindingsVerified", e.reviewId(),
                                "the verify deadline passed first, or this answer was already posted");
                        return;
                    }
                    projection.appendEvent(e.reviewId(), "result", "FindingsVerified",
                            e.result().verifyDropped() + " findings dropped by the verify call");
                    onReviewGenerated(verified);
                    // Only after the post was sent: a failure above leaves the obligation for the sweep.
                    verifyPending.done(e.reviewId(), e.commit(), e.run());
                });
            }
            case CommentsPosted e -> {
                projection.appendEvent(e.reviewId(), "result", "CommentsPosted", e.inline().size() + " inline comments");
                projection.updateStage(e.reviewId(), ReviewProjection.STAGE_POSTING);
                if (postOfAnEarlierRun(e)) {
                    LOG.infof("A post of an earlier run of %s on %s completes no round: a re-run took its place",
                            e.reviewId(), e.commit());
                } else {
                    lifecycle.handle(e.reviewId(), new RecordCommand.RecordCommentsPosted(
                            e.commit(), e.summaryThreadRef(), e.inline().size()));
                }
                // Scope A: every inline finding's comment id is a thread we own — a reply there engages the bot.
                // Record its (path, line) too so the review detail can nest that finding's conversation.
                // (The partial-retry reconstruction branch in the worker emits (anchorKey, 0); such a row simply
                //  won't match a finding loc and its thread falls to General discussion — never lost.)
                for (CommentsPosted.PostedInline inline : e.inline()) {
                    // Key ownership by the THREAD, not the comment: GitLab's discussion id differs from
                    // Ownership is keyed by the THREAD a reply arrives under; what that id is belongs to the
                    // adapter (a comment on GitHub/Bitbucket, a discussion on GitLab).
                    threads.markFindingThread(e.reviewId(), new ThreadRef(inline.threadRef()),
                            inline.path(), inline.line());
                }
                // P4/ADR-027: a finding's thread ref is born here, not at generation, so the rows
                // that keep a null one are exactly those generated and never posted -- a degraded
                // run's partial list, or a per-finding post failure. That distinction is the point.
                findings.recordThreadRefs(e.reviewId(), e.inline());
                // Flag the summary thread so its replies classify as "general" (not a finding). is_ours unchanged.
                threads.markSummaryThread(e.reviewId(), new ThreadRef(e.summaryThreadRef()));
                // ADR-019: a reconciled thread's outcome lands on the timeline and, when the finding
                // is confirmed fixed, flags the thread resolved for the detail view.
                for (var outcome : e.threadOutcomes()) {
                    if (outcome.resolved()) {
                        threads.markResolved(e.reviewId(), new ThreadRef(outcome.threadRef()));
                    }
                    projection.appendEvent(e.reviewId(), "result",
                            outcome.resolved() ? "ThreadResolved" : "ThreadReplied",
                            outcome.status().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' '),
                            outcome.threadRef());
                }
                // Guarded by recordPosted's commit match: a superseded run's CommentsPosted
                // (possible only through the worker's head-re-check race) cannot stamp a
                // snapshot inconsistent with findings_json, which may already hold the
                // newer run's findings.
                projection.recordPosted(e.reviewId(), e.commit(), e.summaryThreadRef(), e.runToken());
                if (e.postedVerdict() != null) {
                    projection.recordPostedVerdict(e.reviewId(), e.commit(), e.postedVerdict(), e.reviewRef(), e.reviewUrl());
                }
                labelFailures.record(e.reviewId(), e.commit(), e.labelFailure());
            }
            case FollowUpGenerated e -> {
                projection.appendEvent(new EventLine(e.reviewId(), "result", "FollowUpGenerated",
                        Previews.of(e.answerText()), e.threadRef().value(), e.triggeringCommentId()));
                if (e.usage() != null) {
                    // Thread AND triggering comment: the worker claims on the pair, so a follow-up's
                    // ledger identity has to be the pair too or turn 2 is dropped as turn 1's redelivery.
                    charge(new ChargeRequest(e.reviewId(),
                            CallRefs.followUpSlot(e.threadRef().value(), e.triggeringCommentId()),
                            ChargeKind.FOLLOWUP), e.usage());
                }
                if (e.decision() != null) {
                    // A reply withdrew the finding (slice 3): recorded now, no verdict is posted until the next round.
                    declines().record(e.reviewId(), new DeclineRecorder.Seen(e.threadRef().value(), e.decision(),
                            DeclineRecorder.WITHDRAWN_NOTE), runs.roundOrUnknown(e.reviewId()));
                }
                projection.touch(e.reviewId());
            }
            case FollowUpPosted e -> {
                // One conversation = one thread ref: count the turn on the ROOT, so a Bitbucket chain
                // (a new comment id per turn) accumulates toward the turn cap like a GitHub thread.
                ThreadRef root = threads.rootOf(e.reviewId(), e.threadRef());
                countTurn(e, root);
                // The bot has now spoken here, so this IS a bot conversation: a further reply must engage
                // without needing another @-mention, which may be the only reason the thread started. Only
                // the answer comment used to be marked, so a thread the bot joined by mention declined the
                // very next reply. The summary thread is excluded deliberately — owning that would make
                // every later top-level PR comment engage the bot.
                if (!root.value().equals(projection.summaryRefOf(e.reviewId()).orElse(null))) {
                    threads.markOurThread(e.reviewId(), root);
                }
                // The bot's answer is itself a comment a human can reply to. On SCMs that thread by
                // immediate parent (Bitbucket), such a reply keys off the answer's id — so mark it owned
                // AND link it to the root, else a reply to the bot's answer isn't recognized as ours and
                // its turns land under a separate ref. Harmless on GitHub/GitLab, which key replies off
                // the stable thread root already.
                threads.markAnswerThread(e.reviewId(), new ThreadRef(e.commentId()), root);
                lifecycle.handle(e.reviewId(), new RecordCommand.RecordFollowUp(e.threadRef(), e.commentId()));
                // Normal completion (fix #5): this reply's mark ends, another outstanding reply's stays (V122). A
                // follow-up's terminal failure never reaches this saga as an event (re-thrown to cs.dlq), so the next
                // run's registerHeader clears it.
                followUpEndings.posted(e);
            }
            case FollowUpDeclined e -> followUpEndings.declined(e);
            case TurnCapNotified e -> followUpEndings.capped(e);
            case ArchivedNotified e -> onArchivedNotified(e);
            case FindingConfirmed e -> {
                // e.threadRef() is null only from a hand-built record (e.g. a DLQ replay) -- both
                // emitters guarantee non-null today. rootOf binds it into a statement, so a null
                // would throw an NPE inside a try whose catch (SQLException) cannot see it, the same
                // hazard onArchivedNotified is already guarded for.
                ThreadRef root = e.threadRef() == null ? null : threads.rootOf(e.reviewId(), e.threadRef());
                projection.appendEvent(e.reviewId(), "result", "FindingConfirmed",
                        "confirmed a finding filed from this conversation", root == null ? null : root.value());
                if (root != null) {
                    // No bumpTurn: filing a finding is not the bot taking a turn in the conversation,
                    // exactly as TurnCapNotified is not. Link the posted confirmation to the root
                    // anyway, so a human's reply to IT — on an SCM that threads by immediate parent —
                    // is recognized as this conversation rather than treated as a fresh thread.
                    threads.markAnswerThread(e.reviewId(), new ThreadRef(e.commentId()), root);
                }
                // appendEvent only writes review_event, which the detail page's live refresh does not
                // watch — it refetches on a summary updated_at bump (same reason FollowUpGenerated
                // touches below). Without this the confirmation's timeline line sat unseen until some
                // unrelated write happened to push a fresh summary.
                projection.touch(e.reviewId());
            }
            case FindingRefused e -> {
                // Same null-guard as FindingConfirmed, and for the same reason.
                ThreadRef root = e.threadRef() == null ? null : threads.rootOf(e.reviewId(), e.threadRef());
                projection.appendEvent(e.reviewId(), "result", "FindingRefused",
                        "refused a /finding — no line to anchor to", root == null ? null : root.value());
                if (root != null) {
                    // Same reasoning as FindingConfirmed: no turn consumed, but the reply is still
                    // linked back to the root so a follow-up reply to it is recognized as this
                    // conversation.
                    threads.markAnswerThread(e.reviewId(), new ThreadRef(e.commentId()), root);
                }
                // Same reason as FindingConfirmed's touch: a /finding refusal is exactly as much a
                // dashboard-visible action as a confirmation, and appendEvent alone never bumps
                // updated_at -- leaving this out would reproduce the same "two symmetric outcomes,
                // only one wired up" shape M1 was about in the first place.
                projection.touch(e.reviewId());
            }
            // Decided and applied under the review's round lock, so a forced re-run cannot start round N+1 between the
            // launch's round check and a refusal that would end it (review of PR #370, code-quality/M-1).
            case HarnessReviewPrepared e -> ifCurrentRun(e.reviewId(), e.commit(), "HarnessReviewPrepared",
                    () -> harnessLaunch.launch(e,
                            decision -> applyHarnessDecision(e.reviewId(), e.commit(), decision)));
            // Never charged here: ReviewRunCharges charged the run once. Round lock, round and commit checks inside.
            case HarnessReviewGenerated e -> harnessResults.acceptGenerated(e);
            // A harness failure names its round: a plain ReviewFailed of round 1 would fail round 2 on the same head
            // (review of PR #370, code-quality/H-1). Round lock, round and commit checks inside, as above.
            case HarnessReviewFailed e -> harnessResults.acceptFailed(e);
            // No commit guard and no round lock: a reply answers a thread, not a round (harness reviews, step 7).
            case HarnessReplyPrepared e -> harnessReplies.launch(e);
            case IntegrationEvent.ChecksFailedLabelled e -> checksFailedLabels.record(e); // round-guarded inside
            // Review agents, increment 2: charged first, then applied under the round lock and the run guard inside.
            case IntegrationEvent.AgentsPlanned e -> agentResults.planned(e);
            case IntegrationEvent.AgentReviewGenerated e -> agentResults.answered(e);
            case IntegrationEvent.FindingsMerged e -> agentResults.merged(e); // verified once, then posted
            case ReviewFailed e -> ifCurrentRun(e.reviewId(), e.commit(), "ReviewFailed", () -> onReviewFailed(e));
            default -> LOG.debugf("No result reaction for %s", event.getClass().getSimpleName());
        }
    }

    /**
     * Filed under the conversation root when the notice replied inside a thread. threadRef is null whenever the notice
     * went to the top-level PR comment (the /review and PR-update paths, the common case), and rootOf binds it into a
     * statement, so a null would throw an NPE inside a try whose catch (SQLException) cannot see it. No bumpTurn: a
     * notice that answers nothing must not consume one of the thread's turns.
     */
    private void onArchivedNotified(ArchivedNotified e) {
        String threadRef = e.threadRef() == null ? null : threads.rootOf(e.reviewId(), e.threadRef()).value();
        projection.appendEvent(e.reviewId(), "result", "ArchivedNotified",
                "told the pull request this review is archived", threadRef);
    }

    /**
     * The verify pass on the API path (review quality increment 7c, design §6): with a MINOR or higher finding to
     * check, one {@code VerifyFindings} call, under the same pre-spend checks as the review call; its
     * {@code FindingsVerified} then posts. With nothing to check the review posts at once. A verify that may not be
     * paid for, or has no SCM credential, posts the review unverified with a note: the review was already paid for, and
     * losing it costs more than an unchecked finding.
     */
    boolean verifyThenPost(ReviewGenerated e) { // true: posted, or held for the verify sweep; false: nothing sent
        if (e.result().degraded() || e.result().findings().stream().noneMatch(ResultSaga::verifiable)) {
            return onReviewGenerated(e);
        }
        DefaultLlm llm = workerLlmCredentials.resolveForReview(e.reviewId());
        if (!llm.isSpendable()) {
            return postUnverified(e, "the review's model may not be paid for now", llm.detail());
        }
        dev.codespire.orchestrator.caps.SpendGate.Decision spendDecision = spendGate.decide();
        if (spendDecision.refused()) {
            return postUnverified(e, "a spending cap refused the call", spendDecision.refusal().logDetail());
        }
        java.util.Optional<String> scmCredential = workerCredentials.packForReview(e.reviewId());
        if (scmCredential.isEmpty()) {
            return postUnverified(e, "the repository's account is unavailable", "no enabled SCM provider");
        }
        int run = runs.currentRun(e.reviewId());
        // Held first: if the command or its answer is lost, the deadline sweep posts this result unverified.
        verifyPending.hold(e, run, java.time.Instant.now().plusSeconds(verifyDeadlineSeconds));
        timeline.record("result", "VerifyFindings", e.reviewId(), e.result().findings().size() + " findings to verify");
        commands.emit(new ActionCommand.VerifyFindings(e.reviewId(), ReviewIds.parse(e.reviewId()).repo(), e.prId(),
                e.commit(), run, e.result(), e.verdicts(), scmCredential.get(), llm.packed()));
        return true;
    }

    /**
     * A post obligation the sweep handed out (7c): the deadline won (post the original unverified), or a won post never
     * completed (post it again). Posted only while the run that sent the verify is the current one; a superseded or
     * re-run review drops it.
     */
    public void acceptVerifyPost(VerifyPendingStore.Due due) {
        ReviewGenerated post = due.post();
        ifCurrentRun(post.reviewId(), post.commit(), "VerifyPost", () -> {
            if (due.run() != runs.currentRun(post.reviewId())) {
                timeline.record("result", "dropped:VerifyPost", post.reviewId(), "an earlier run's post");
                return;
            }
            switch (due.winner()) {
                case DEADLINE -> postUnverified(post, "the verify call did not answer in time", "verify deadline passed");
                case ANSWER -> onReviewGenerated(post);
            }
        });
    }

    /** INFO and NIT never block, and 7a lets them stand without a scenario, so they are not verified. */
    private static boolean verifiable(dev.codespire.contract.review.Finding finding) {
        return finding.severity() != dev.codespire.contract.review.Severity.INFO
                && finding.severity() != dev.codespire.contract.review.Severity.NIT;
    }

    /** Posts the review as generated, with a note in its summary that its findings were not verified, and why. */
    private boolean postUnverified(ReviewGenerated e, String reason, String detail) {
        timeline.record("result", "skipped:VerifyFindings", e.reviewId(), detail);
        LOG.warnf("Posting %s unverified — %s", e.reviewId(), detail);
        List<String> notes = new java.util.ArrayList<>(e.result().inputNotes());
        notes.add("The findings were not verified: " + reason + ".");
        return onReviewGenerated(new ReviewGenerated(e.reviewId(), e.prId(), e.commit(), e.result().withInputNotes(notes),
                e.verdicts(), e.reconcileUsage()));
    }

    /**
     * Everything a {@code ReviewGenerated} does that belongs to the CURRENT run: project the outcome,
     * reconcile against the prior run, and post. The charge is deliberately not here — it is written
     * before this runs, because spend is a fact about a call that already happened rather than a step
     * in the run's progress.
     */
    private boolean onReviewGenerated(ReviewGenerated generated) { // true when its PostComments was sent
        // Round-aware re-review, slice 3: a verdict on a thread declined since this review started is dropped first.
        ReviewGenerated e = new ReviewGenerated(generated.reviewId(), generated.prId(), generated.commit(),
                generated.result(), declines().withoutDeclined(generated.reviewId(), generated.verdicts()),
                generated.reconcileUsage());
        projection.appendEvent(e.reviewId(), "result", "ReviewGenerated",
                e.result().findings().size() + " findings");
        int round = runs.roundOrUnknown(e.reviewId());
        var repo = ReviewIds.parse(e.reviewId()).repo();
        var filtered = recordCorpusThenHide(e, round, repo);
        ReviewResult visible = filtered.result();

        projection.recordOutcome(e.reviewId(), visible, ReviewProjection.STAGE_COMMENTS);
        java.util.Optional<PriorRun> prior = projection.priorRunFor(e.reviewId());
        String priorSummaryRef = prior.map(PriorRun::summaryThreadRef).orElse(null);
        if (!e.verdicts().isEmpty()) {
            projection.recordReconciliation(e.reviewId(), e.verdicts(),
                    prior.map(PriorRun::findings).orElse(List.of()));
        }
        // Carry-forward baseline for the NEXT follow-up (ADR-019): unconditional, so a first review stores just its own
        // findings (recordPosted's COALESCE keeps first-review posted_findings_json unchanged).
        projection.recordOpenFindings(e.reviewId(), visible, e.verdicts(),
                prior.map(PriorRun::findings).orElse(List.of()));
        declines().recordVerdicts(e.reviewId(), e.verdicts(), round);
        projection.setNote(e.reviewId(), noteFor(visible));
        lifecycle.handle(e.reviewId(), new RecordCommand.RecordReviewOutcome(
                e.commit(), visible.findings().size(),
                Integer.toHexString(visible.summary().hashCode())));
        return postReview(e, filtered, priorSummaryRef);
    }

    /** The verdict (ADR-047 D4, V115), the label (V120) and the CI hold (V121), sent as this run's PostComments. */
    private boolean postReview(ReviewGenerated e, dev.codespire.orchestrator.memory.PreferenceFilter.Filtered filtered,
                            String priorSummaryRef) {
        ReviewPostSettings settings = new ReviewPostSettings(new ReviewPostSettings.Sources(projection, repositories,
                repositoryAccounts, checksWaits, runs, new ReviewPostSettings.RoundLimitSources(roundLimit, roundState)));
        ReviewVerdictDecision.Decision decision = settings.decide(e, filtered.result());
        projection.appendEvent(e.reviewId(), "result", "ReviewVerdictDecided", decision.detail());
        // Before the post is sent, so the land gate never sees this round complete without its hold (plan review C2).
        if (settings.heldByRoundLimit()) {
            roundState.markRoundLimit(e.reviewId(), e.commit());
        }
        // The worker marks this run's review with its token, so a re-run on the same head posts beside the earlier one.
        String runToken = projection.runTokenOf(e.reviewId()).orElse(null);
        return emitWithCredential(e.reviewId(), "PostComments", cred -> new ActionCommand.PostComments(
                e.reviewId(), ReviewIds.parse(e.reviewId()).repo(), e.prId(), e.commit(),
                settings.posted(e, filtered.result()), cred, e.verdicts(), priorSummaryRef, filtered.suppressedCount())
                .withVerdict(decision.assessment(), decision.verdict(), decision.mayApprove())
                .withRunToken(runToken)
                .withVerdictLabels(settings.verdictLabels(e, decision))
                // The approval says what it rests on: the pull request's declined findings (slice 3, spec §7).
                .withDeclined(projection.priorRunFor(e.reviewId()).map(PriorRun::decided).orElse(List.of())));
    }

    /**
     * A post of an earlier run on the same head: a forced re-run replaced the run token after that run's post was sent
     * (round-aware re-review slice 4, final review I1). The aggregate guards a completion by commit only, so the late
     * post would complete the new run and count as a round after a Re-run as full review, which would then review in
     * DELTA. Its comments were posted and are kept; it completes nothing. An older worker sends no token, and an
     * unreadable token is no answer: both keep today's behaviour.
     */
    private boolean postOfAnEarlierRun(CommentsPosted e) {
        if (e.runToken() == null) {
            return false;
        }
        try {
            return projection.runTokenOf(e.reviewId()).map(current -> !current.equals(e.runToken())).orElse(false);
        } catch (RuntimeException unreadable) { // the completion is the safer answer: it was today's behaviour
            LOG.errorf(unreadable, "Could not read the run token of %s -- recording its post", e.reviewId());
            return false;
        }
    }

    /** Records declined findings (round-aware re-review, slice 3). */
    private DeclineRecorder declines() {
        return new DeclineRecorder(new DeclineRecorder.Sinks(lifecycle, findings, projection));
    }

    /**
     * Writes the durable corpus, then applies the approved preferences to what the reviewer posts.
     *
     * <p><b>The order of these two is load-bearing, which is why they live together.</b>
     *
     * <p>{@code recordGenerated} is the ONE write that sees the UNFILTERED set: the corpus has to
     * hold what the model actually said, including what a preference then hid, or a wrong preference
     * could never be counted. Its round comes from {@code ReviewRuns} (which counts
     * {@code ReviewRequested}) rather than {@code review_status.attempt}, the auto-retry counter that
     * would give one paid review several round numbers.
     *
     * <p>The filter then runs ABOVE every other write in the caller. {@code recordOpenFindings}
     * builds the carry-forward that becomes the next round's {@code PriorRun}, and the worker turns
     * every prior finding into the review prompt's EXCLUSION list. Filtering after it put suppressed
     * findings into that list, so the next round told the model not to raise them — and revoking the
     * preference could not bring them back, because the filter had nothing left to un-hide. That is
     * exactly the property making a counted filter better than prompt injection, so losing it left
     * the feature with the failure mode it was designed to avoid.
     *
     * <p>Verdicts ride the same event (empty on a first review) and judge findings from ANY earlier
     * round — {@code priorRun} is the carried-forward open set, not the previous round.
     */
    private dev.codespire.orchestrator.memory.PreferenceFilter.Filtered recordCorpusThenHide(
            ReviewGenerated e, int round, dev.codespire.contract.scm.RepoRef repo) {
        findings.recordGenerated(e.reviewId(), round, e.commit(), e.result().findings());
        findings.recordVerdicts(e.reviewId(), round, e.verdicts());
        var filtered = preferenceFilter.apply(repo, e.result());
        recordSuppressions(e.reviewId(), round, filtered);
        return filtered;
    }

    /** Groups the hidden findings by the preference responsible, so each batch names its cause. */
    private void recordSuppressions(String reviewId, int round,
            dev.codespire.orchestrator.memory.PreferenceFilter.Filtered filtered) {
        if (filtered.suppressed().isEmpty()) {
            return;
        }
        var byPreference = filtered.suppressed().stream().collect(java.util.stream.Collectors
                .groupingBy(dev.codespire.orchestrator.memory.PreferenceFilter.Suppression::preferenceId));
        byPreference.forEach((preferenceId, hidden) -> findings.markSuppressed(reviewId, round,
                new dev.codespire.orchestrator.readmodel.SuppressionBatch(preferenceId,
                        hidden.stream().map(h -> new dev.codespire.orchestrator.readmodel
                                .SuppressionBatch.Location(
                                        h.finding().path(), h.finding().range().startLine())).toList())));
    }

    /**
     * The single note field, from the most severe thing true of this run — or null, which CLEARS it.
     *
     * <p>Always writing it is the point. {@code degraded} is written on every outcome so the
     * attention row can clear; the note was not, so a round-2 run that parsed cleanly left round 1's
     * "this run reviewed nothing" text sitting on a row whose flag was now false, whose findings were
     * populated, and which raised no row. The two halves of the same fact disagreed, and the note is
     * the half an operator actually reads.
     */
    static String noteFor(ReviewResult result) {
        if (result.degraded() && result.findings().isEmpty()) {
            return "The model returned no usable review — no findings could be parsed from its "
                    + "response, so this run reviewed nothing. It was still charged. Re-run it; if it "
                    + "repeats, raise the model's output cap.";
        }
        if (result.degraded()) {
            // Parsed, but the provider stopped at its output limit. Some findings exist and an
            // unknown number do not, which is a different fact from "nothing came back" and needs a
            // different sentence — telling an operator their review is empty when it is merely
            // partial sends them looking for the wrong problem.
            return "The model's response was cut off at its output limit, so this review is partial "
                    + "— findings beyond the cut were never produced. Re-run it; if it repeats, raise "
                    + "the model's output cap.";
        }
        return PartialReviewSentence.of(result);
    }

    /**
     * Bounded auto-retry (C8). A retryable failure with budget left restarts the
     * pipeline from FetchDiff (same as a manual re-push, but automatic and
     * capped) — the LLM/comment idempotency stores make the re-run safe. When the
     * budget is exhausted, the provider is gone, or the failure is permanent, the
     * run fails terminally so the aggregate leaves REVIEWING instead of stalling.
     */
    void onReviewFailed(ReviewFailed e) {
        projection.appendEvent(e.reviewId(), "result", "ReviewFailed", "failed at " + e.phase());
        ReviewIds.Parsed parsed = ReviewIds.parse(e.reviewId());
        int attempt = projection.currentAttempt(e.reviewId());
        // Read once per failure so the decision, the log and the operator-facing note cannot disagree
        // if Settings changes the budget mid-flight.
        int budget = maxAttempts();

        if (e.retryable() && attempt < budget) {
            // The credential is checked NOW rather than at dispatch: a provider that has been removed
            // makes the retry pointless, and failing here keeps the terminal reason accurate.
            if (workerCredentials.packForReview(e.reviewId()).isPresent()) {
                int next = attempt + 1;
                // Backing off has to outlive this method: the consumer is ordered per partition, so
                // sleeping here would stall every other review on it. The due time is persisted and a
                // sweeper dispatches it (ReviewRetryScheduler) — which also survives a restart.
                java.time.Duration delay = reviewPolicy.retryDelay(next);
                LOG.warnf("Review %s hit a retryable failure at %s — auto-retry %d/%d in %ds (error: %s)",
                        e.reviewId(), e.phase(), next, budget, delay.toSeconds(), e.error());
                projection.scheduleRetry(e.reviewId(), next,
                        "Transient failure at " + e.phase() + " — retrying in " + humanDelay(delay)
                                + " (attempt " + next + "/" + budget + ").",
                        java.time.Instant.now().plus(delay));
                timeline.record("result", "retry:" + e.phase(), e.reviewId(),
                        "retryable failure — auto-retry " + next + "/" + budget + " in " + humanDelay(delay));
                // The retry is scheduled above — this review's own lifecycle handling is done. Recording
                // the credential fact runs last, so a persistence failure here cannot swallow the retry.
                if (e.credentialRejected()) {
                    markCredentialRejected(e.reviewId());
                }
                return;
            }
        }

        // Terminal: budget exhausted, provider gone, or a permanent failure. Drop any retry that was
        // already scheduled, so a run that ends here is not resurrected by the sweeper.
        projection.clearScheduledRetry(e.reviewId());
        String note = terminalNote(e, attempt, budget);
        LOG.errorf("Review %s failed terminally at %s (attempt %d/%d, retryable=%s, error: %s) — %s",
                e.reviewId(), e.phase(), attempt, budget, e.retryable(), e.error(), note);
        // Status, stage, note and the provider/worker error the UI shows, in one status-guarded write:
        // a refusal is a read-model refinement of the same terminal state, and this saga is the second
        // writer of it (DomainEventSink is the first). Writing unguarded relabelled a policy decision as
        // an infrastructure failure on any replay of this event.
        projection.projectTerminalFailure(e.reviewId(), phaseStage(e.phase()), note, e.error());
        // Force non-retryable so the decider yields ReviewFailedTerminally and the run leaves REVIEWING.
        lifecycle.handle(e.reviewId(), new RecordCommand.RecordFailure(e.commit(), e.phase(), false));
        // Recording the credential fact runs last, so a persistence failure here cannot swallow the
        // review's own terminal handling above.
        if (e.credentialRejected()) {
            markCredentialRejected(e.reviewId());
        }
    }

    /**
     * End a review because policy refused to spend on it. Mirrors {@link #onReviewFailed}'s terminal
     * shape so the aggregate leaves REVIEWING — without that the review sits there until REVIEW_STUCK
     * fires, blaming a webhook or a worker for what was a deliberate decision, and ADR-024's archive
     * guard refuses to clear anything still 'reviewing'.
     *
     * <p>Status is 'refused', not 'failed': the archive guard, the attention queries and the reviews
     * list all key on status, so filing a policy decision as an infrastructure failure would put it in
     * the same bucket as a genuine outage. This project split pr_state out of status for the same
     * reason — two different facts cannot share one badge.
     *
     * <p>{@code setError} is deliberately NOT called. There is no provider or worker error here, and
     * populating it would make the detail page show an infrastructure error for a policy decision.
     */
    private void refuse(String reviewId, String commit, String phase, int stage, CapRefusal refusal) {
        projection.clearScheduledRetry(reviewId);
        timeline.record("result", "refused:" + phase, reviewId, refusal.detail());
        projection.updateStatus(reviewId, "refused", stage);
        projection.setNote(reviewId, refusal.note());
        // logDetail, not detail: the log is the one surface no viewer reads, so it is where the
        // configured limit belongs beside the measured figure.
        LOG.warnf("Refused %s for %s — %s", phase, reviewId, refusal.logDetail());
        // retryable=false, so the decider yields a terminal state and the run leaves REVIEWING.
        lifecycle.handle(reviewId, new RecordCommand.RecordFailure(commit, phase, false));
    }

    /**
     * Harness reviews, steps 5 and 6: routes a start's or a launch's decision, and is true when the review was decided
     * on the repository's harness (preparing, started, refused or dropped), so no {@code GenerateReview} follows.
     */
    private boolean applyHarnessDecision(String reviewId, String commit, HarnessReviewStart.Decision decision) {
        switch (decision) {
            case HarnessReviewStart.NotHarness ignored -> {
                return false;
            }
            case HarnessReviewStart.Preparing preparing -> {
                timeline.record("result", "harness-prepare", reviewId, preparing.harness());
                projection.setNote(reviewId, preparing.note());
            }
            case HarnessReviewStart.Started started -> {
                timeline.record("result", HARNESS_PHASE + ":" + started.runId(), reviewId, started.harness());
                projection.setNote(reviewId, started.note());
            }
            case HarnessReviewStart.Refused refused -> refuseHarness(reviewId, commit, refused);
            case HarnessReviewStart.Dropped dropped -> closedDrops.apply(reviewId, dropped); // ends a closed PR's review
        }
        return true;
    }

    /** {@link #refuse}'s terminal shape for a harness refusal, plus the reason the attention feed shows. */
    private void refuseHarness(String reviewId, String commit, HarnessReviewStart.Refused refused) {
        projection.clearScheduledRetry(reviewId);
        timeline.record("result", "refused:" + HARNESS_PHASE, reviewId, refused.reason());
        projection.updateStatus(reviewId, "refused", ReviewProjection.STAGE_REVIEW);
        projection.setNote(reviewId, refused.note());
        projection.setHarnessRefusal(reviewId, refused.attentionReason());
        LOG.warnf("Refused the harness review of %s — %s", reviewId, refused.attentionReason());
        lifecycle.handle(reviewId, new RecordCommand.RecordFailure(commit, HARNESS_PHASE, false));
    }

    /** Package-private passthrough: the gates that call {@link #refuse} arrive in later tasks, and
     *  widening the method itself would make a saga-internal transition part of the bean's API. */
    void refuseForTest(String reviewId, String commit, String phase, int stage, CapRefusal refusal) {
        refuse(reviewId, commit, phase, stage, refusal);
    }

    /**
     * Whether this diff exceeds either configured limit. Both figures are always named together
     * ({@link CapRefusal#diffTooLarge}), independent of which one tripped it, so the operator reads one
     * sentence rather than guessing which axis was the actual cause.
     *
     * <p>An unset limit never compares — {@code OptionalInt}/{@code OptionalLong} being empty is
     * itself the "unlimited" case, not a zero to compare against.
     *
     * <p><b>Refuses on {@code >}, where the spend gate refuses on {@code >=}, deliberately.</b> A size
     * limit is a ceiling a diff may reach: a 100-file limit says a 100-file diff is reviewable. A budget
     * is exhausted once it has been consumed, so reaching a 100-call cap means the 101st call must not
     * happen. Stated on both sides because {@code SpendGate} exists precisely because two money
     * comparisons are free to drift, and an undocumented difference between the gates is
     * indistinguishable from exactly that drift. Both boundaries are asserted ({@code DiffSizeGateTest},
     * {@code SpendGateTest}).
     */
    private CapRefusal diffSizeDecision(DiffFetched e) {
        OptionalInt maxFiles = capPolicy.maxChangedFiles();
        if (maxFiles.isPresent() && e.changedFiles() > maxFiles.getAsInt()) {
            return CapRefusal.diffTooLarge(e.changedFiles(), e.sizeBytes());
        }
        OptionalLong maxBytes = capPolicy.maxDiffBytes();
        if (maxBytes.isPresent() && e.sizeBytes() > maxBytes.getAsLong()) {
            return CapRefusal.diffTooLarge(e.changedFiles(), e.sizeBytes());
        }
        return CapRefusal.allow();
    }

    /**
     * Turn one review's 401 into a standing fact about its provider, so the operator sees a
     * credential to rotate instead of a review that failed for no visible reason.
     *
     * <p>The stored detail is a fixed string, never the provider's response body: a 401 body is a
     * plausible place for a token to be echoed back, and this text is persisted and rendered.
     */
    private void markCredentialRejected(String reviewId) {
        providers.resolveForReview(reviewId).ifPresentOrElse(
                provider -> providerRegistry.recordCheck(provider.id(), false,
                        "Authentication rejected (HTTP 401)"),
                () -> LOG.warnf("Credential rejected for review %s but its provider could not be "
                        + "resolved — not recording", reviewId));
    }

    /** "8s" / "2m 30s" — the note is read by an operator wondering why nothing is happening yet. */
    static String humanDelay(java.time.Duration delay) {
        long seconds = Math.max(0, delay.toSeconds());
        if (seconds < 60) {
            return seconds + "s";
        }
        long remainder = seconds % 60;
        return remainder == 0 ? (seconds / 60) + "m" : (seconds / 60) + "m " + remainder + "s";
    }

    private String terminalNote(ReviewFailed e, int attempt, int maxAttempts) {
        if (e.retryable() && attempt >= maxAttempts) {
            return "Failed at " + e.phase() + " after " + attempt + " attempts (retry budget exhausted).";
        }
        if (e.retryable()) {
            return "Failed at " + e.phase() + " — provider unavailable, cannot retry.";
        }
        return "Failed terminally at " + e.phase() + ".";
    }

    /**
     * A paid command that will not be issued, said out loud: timeline note, dashboard note and a WARN.
     * The dashboard note is what turns "nothing happened" into "here is what to fix" — the same shape
     * as {@link #emitWithCredential}'s missing-provider skip.
     */
    private void skipUnspendable(String reviewId, String phase, DefaultLlm llm) {
        timeline.record("result", "skipped:" + phase, reviewId, llm.detail());
        projection.setNote(reviewId, llm.note());
        LOG.warnf("Skipping %s for %s — %s", phase, reviewId, llm.detail());
    }

    /**
     * Resolve the workspace's provider credential (ADR-015) and emit the built
     * command. If the provider was disabled/removed mid-review the credential is
     * absent, so the command is skipped with a visible note rather than emitted
     * uncredentialed.
     */
    private boolean emitWithCredential(String reviewId, String phase, // true when the command was sent
                                    java.util.function.Function<String, ActionCommand> build) {
        String workspace = ReviewIds.parse(reviewId).repo().workspace();
        java.util.Optional<String> cred = workerCredentials.packForReview(reviewId);
        if (cred.isEmpty()) {
            timeline.record("result", "skipped:" + phase, reviewId,
                    "provider unavailable for workspace " + workspace + " — cannot issue " + phase);
            projection.setNote(reviewId,
                    "Provider for " + workspace + " is disabled or removed — " + phase + " not issued.");
            LOG.warnf("Skipping %s for %s — no enabled provider for workspace %s", phase, reviewId, workspace);
            return false;
        }
        commands.emit(build.apply(cred.get()));
        return true;
    }

    /**
     * Which paid call this is. {@code slot} is {@link CallRefs#reviewSlot} for a review or reconcile
     * call and {@link CallRefs#followUpSlot} for a follow-up — between them these carry the worker's
     * whole idempotency identity, so the ref derived from one is stable across redelivery and distinct
     * across genuinely separate calls.
     */
    private record ChargeRequest(String reviewId, String slot, ChargeKind kind) {
    }

    /**
     * The paid calls one {@code ReviewGenerated} stands for: the review call, and the ADR-019 reconcile
     * call when a follow-up commit triggered one. Both share the run-discriminated slot, since both
     * were made for this run of this commit.
     */
    private void chargeGeneratedCalls(ReviewGenerated e) {
        ModelUsage reviewUsage = e.result().usage();
        if (reviewUsage == null && !ReviewResult.NO_CALL_SUMMARY.equals(e.result().summary())) {
            // A no-call Re-run (round-aware re-review, slice 3) paid for nothing and is not a defect.
            // Guarded like the two sibling sites below, which is what this one was missing:
            // charge() dereferences the usage for the model name, so a usage-less result
            // NPE'd the WHOLE handler into cs.dlq — findings, verdicts and PostComments with
            // it. Not charged either: llm_charge.model is NOT NULL and there is no model to
            // name, and a blank one would feed latestModelFor and render the review's real
            // spend as "no charges recorded yet".
            //
            // WARN rather than silence because this cannot happen by design:
            // TokenUsageMapper always answers a ModelUsage (a null input yields an
            // unreconciled TOTAL), so a null here means the worker emitted a result with no
            // accounting at all — a defect upstream, not a case to absorb. Recording nothing
            // quietly would hide it behind an empty cost card.
            LOG.warnf("No usage on ReviewGenerated for %s — no charge recorded; the worker"
                    + " emitted a result without token accounting", e.reviewId());
        }
        if (reviewUsage == null && e.reconcileUsage() == null) {
            return; // nothing was paid for, so do not spend a query resolving which run this is
        }
        String slot = CallRefs.reviewSlot(e.commit(), runs.currentRun(e.reviewId()));
        if (reviewUsage != null) {
            charge(new ChargeRequest(e.reviewId(), slot, ChargeKind.REVIEW), reviewUsage);
        }
        if (e.reconcileUsage() != null) {
            charge(new ChargeRequest(e.reviewId(), slot, ChargeKind.RECONCILE), e.reconcileUsage());
        }
    }

    /** The verify call one {@code FindingsVerified} stands for (7c), in the same run slot as its review call. */
    private void chargeVerifyCall(FindingsVerified e) {
        if (e.verifyUsage() == null) {
            return; // no call was paid for: nothing to check, or the call failed before it answered
        }
        // The run that sent the call, carried on the answer: a replay after the next run started keeps its key.
        String slot = CallRefs.reviewSlot(e.commit(), e.run());
        charge(new ChargeRequest(e.reviewId(), slot, ChargeKind.VERIFY), e.verifyUsage());
    }

    /** Price a call and append its lines. */
    private void charge(ChargeRequest request, ModelUsage usage) {
        List<ChargeLine> lines = llmModels.priceCall(usage.model(), usage);
        projection.recordCharges(ChargeCall.forReview(request.reviewId(),
                CallRefs.of(request.reviewId(), request.slot(), request.kind()),
                request.kind(), usage.model(), lines));
    }

    /** ADR-013: a superseded/cancelled run's results never trigger the next command. */
    private void ifCurrentRun(String reviewId, String commit, String phase, Runnable action) {
        ReviewState state = lifecycle.currentState(reviewId);
        if (state.isReviewing() && Objects.equals(commit, state.currentCommit())) {
            action.run();
        } else {
            timeline.record("result", "dropped:" + phase, reviewId, "stale run — superseded or cancelled");
        }
    }

    /** Map a worker failure phase to the pipeline step it stalled on. */
    private static int phaseStage(String phase) {
        String p = phase == null ? "" : phase.toLowerCase(java.util.Locale.ROOT);
        if (p.contains("diff")) {
            return ReviewProjection.STAGE_DIFF;
        }
        if (p.contains("context")) {
            return ReviewProjection.STAGE_CONTEXT;
        }
        if (p.contains("comment") || p.contains("post")) {
            return ReviewProjection.STAGE_COMMENTS;
        }
        return ReviewProjection.STAGE_REVIEW; // generate / llm / unknown
    }

    /**
     * An answer posted since the turn receipts exist says so and is counted once, however often its event comes
     * back. One recorded before them (no {@code countsTurn}) may or may not be in the count already, and nothing
     * durable says which, so it is filed under the root and never counted: the thread may get one more answer
     * before its cap, never one fewer (review of PR #371, code-quality/M-1).
     */
    private void countTurn(FollowUpPosted e, ThreadRef root) {
        if (e.countsTurn()) {
            threads.bumpTurn(e.reviewId(), root, e.commentId());
        } else {
            threads.fileAnswer(e.reviewId(), root, e.commentId());
        }
    }

    private String reviewIdOf(IntegrationEvent event) {
        return switch (event) {
            case DiffFetched e -> e.reviewId();
            case ContextAssembled e -> e.reviewId();
            case ReviewGenerated e -> e.reviewId();
            case FindingsVerified e -> e.reviewId();
            case CommentsPosted e -> e.reviewId();
            case FollowUpGenerated e -> e.reviewId();
            case FollowUpPosted e -> e.reviewId();
            case FollowUpDeclined e -> e.reviewId();
            case TurnCapNotified e -> e.reviewId();
            case ArchivedNotified e -> e.reviewId();
            case FindingConfirmed e -> e.reviewId();
            case FindingRefused e -> e.reviewId();
            case ReviewFailed e -> e.reviewId();
            case HarnessReviewPrepared e -> e.reviewId();
            case HarnessReviewGenerated e -> e.reviewId();
            case HarnessReviewFailed e -> e.reviewId();
            case HarnessReplyPrepared e -> e.reviewId();
            case IntegrationEvent.ChecksFailedLabelled e -> e.reviewId();
            case IntegrationEvent.AgentsPlanned e -> e.reviewId();
            case IntegrationEvent.AgentReviewGenerated e -> e.reviewId();
            case IntegrationEvent.FindingsMerged e -> e.reviewId();
            default -> "";
        };
    }
}
