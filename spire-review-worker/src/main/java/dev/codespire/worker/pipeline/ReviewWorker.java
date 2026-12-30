package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.worker.adapters.WorkerLlmProvider;
import dev.codespire.worker.adapters.WorkerScmClients;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.llm.FindingsParser;
import dev.codespire.llm.ReviewPromptBuilder;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;

/**
 * The review worker: GenerateReview (re-fetch diff by commit -> prompt -> LLM
 * -> parse findings) and PostComments (idempotent, anchor-validated).
 *
 * Posting rules (ADR-013 / SECURITY.md):
 * - the PR head is re-checked before the LLM call and before posting — if it
 *   moved (webhook not yet processed), the run is abandoned quietly instead of
 *   attributing findings to the wrong commit;
 * - every comment slot is CLAIMED in comment_idempotency before the external
 *   call; posted ids are persisted and REUSED to reconstruct CommentsPosted on
 *   redelivery — at-least-once delivery never duplicates or silently loses;
 * - one finding's posting failure never aborts the batch; transient SCM/LLM
 *   failures are marked retryable, only permanent ones terminal;
 * - findings whose cited line is not in the diff fold into the summary;
 * - model output is sanitized (raw HTML escaped) and posted as markdown TEXT;
 *   suggestions render as fenced code the human applies — never auto-applied.
 */
@ApplicationScoped
public class ReviewWorker {
    java.time.Clock postClock = java.time.Clock.systemUTC();

    private static final Logger LOG = Logger.getLogger(ReviewWorker.class);
    static final String SUMMARY_KEY = "SUMMARY";

    @Inject
    WorkerScmClients scm;

    @Inject
    WorkerLlmProvider llm;

    @Inject
    CommentIdempotencyStore idempotency;

    @Inject
    ResultsEmitter results;

    @Inject
    PromptLog promptLog;

    @Inject
    AssembledContextReader contextReader;

    @Inject
    ObjectMapper mapper;

    /** Fixed pacing sleep between successful inline posts — avoids GitHub's secondary rate
     *  limit on bursty comment creation. 0 disables it (tests). */
    @ConfigProperty(name = "spire.scm.inline-post-throttle-ms", defaultValue = "500")
    long inlinePostThrottleMs;

    /** Upper bound on the backoff sleep for a single rate-limited inline post retry. */
    @ConfigProperty(name = "spire.scm.rate-limit-retry-cap-seconds", defaultValue = "120")
    long rateLimitRetryCapSeconds;

    /** Ceiling on TOTAL inline-retry sleep across every finding in one postComments message.
     *  Budgeted against the ack threshold, NOT max.poll.interval.ms: SmallRye pauses fetching
     *  rather than polling, so a long hold cannot trip the poll interval or cause a rebalance —
     *  what it can do is age the record past throttled.unprocessed-record-max-age.ms and fail the
     *  channel. LlmTimeoutBudget.NON_LLM_OVERHEAD_MS covers this sleep and refuses a pairing without room for it. */
    @ConfigProperty(name = "spire.scm.rate-limit-budget-seconds", defaultValue = "180")
    long rateLimitBudgetSeconds;
    /** Look immediately on the ordered consumer. The scheduler owns any wait between attempts. */
    UncertainPost uncertain = new UncertainPost(0, System::nanoTime);

    /** Idempotency slot for the paid LLM call itself (finding H4). */
    static final String LLM_KEY = "LLM";
    /**
     * The LLM claim of a re-review, followed by the prior head: the stored result holds the scope bound against that
     * head, so a run of the same commit after another baseline (a force push back to it) pays again.
     */
    static final String LLM_AFTER_PREFIX = "LLM@";

    /** What the review call reads besides the command: PR, diff, context, model, inter-head diff. */
    private record ReviewMaterial(PullRequest pr, Diff diff, List<ContextItem> context,
                                  WorkerLlmProvider.LlmClient client, InterHeadDiff interHead) {
    }

    public void generateReview(GenerateReview command) {
        try {
            WorkerScmClients.Clients clients = scm.forCommand(command);
            DiffSource diffSource = clients.diff();
            PullRequest pr = diffSource.fetchPullRequest(command.repo(), command.prId());
            if (!Commits.matches(pr.headCommit(), command.commit())) {
                LOG.infof("Abandoning GenerateReview for %s: PR head moved past %s",
                        command.reviewId(), command.commit());
                return;
            }
            if (NoChangeReview.emitted(command, results)) { // slice 3: a same-head Re-run with nothing open
                return;
            }
            Diff diff = diffSource.fetchDiff(command.repo(), command.prId(), command.commit());
            List<ContextItem> context = contextReader.load(command.contextRef(), command.agents().maxRepoAgents());
            WorkerLlmProvider.LlmClient client = llm.forCommand(command);
            ReconcileCall.Reconciliation reconciliation =
                    reconcileFirst(command, new ReconcileCall.Sources(clients, diff, client));
            // Review agents, increment 2: agents that run separately are announced, and this command makes no review call.
            Optional<IntegrationEvent.AgentsPlanned> planned = LeadPlan.of(command, context, reconciliation.outcome());
            if (planned.isPresent()) {
                results.emit(planned.get());
                return;
            }
            // A supplier: the inter-head diff is fetched only after the claim, so a redelivery never refetches it.
            claimThenReview(command, () -> new ReviewMaterial(pr, diff, context, client, new ReviewBase(idempotency,
                    diffSource, ReviewBase.Target.of(command.reviewId(), pr)).deltaOf(InterHeadDiff.forReviewWithin(
                    diffSource, command, diff), diff, command.commit())), reconciliation);
        } catch (RuntimeException e) {
            Throwable cause = WorkerFailures.unwrap(e);
            if (WorkerFailures.isCommitGone(cause)) {
                LOG.infof("Abandoning GenerateReview for %s: diff 404 — commit force-pushed away (%s)",
                        command.reviewId(), cause.getMessage());
                return;
            }
            LOG.warnf(cause, "GenerateReview failed for %s", command.reviewId());
            results.emit(new ReviewFailed(command.reviewId(), command.commit(), "generate",
                    cause.getMessage(), WorkerFailures.isRetryable(cause), command.attempt(),
                    WorkerFailures.isCredentialRejected(cause)).withLlmKeyId(llm.payerOf(command)).withRun(command.agents().run()));
        }
    }

    /**
     * ADR-019: reconcile (its own claim) runs before the review's LLM_KEY claim. Skipped when there are no prior
     * findings to judge: that call is guaranteed to yield zero verdicts, so paying for it would be pure waste (the
     * summary-update path does not depend on verdicts either, so skipping is otherwise a no-op).
     */
    private ReconcileCall.Reconciliation reconcileFirst(GenerateReview command, ReconcileCall.Sources sources) {
        PriorRun prior = command.priorRun();
        if (prior == null || prior.findings().isEmpty()) {
            return ReconcileCall.Reconciliation.NONE;
        }
        return new ReconcileCall(new ReconcileCall.Ports(idempotency, promptLog, mapper)).run(command, sources);
    }

    /**
     * Command-level dedup (finding H4): a redelivered GenerateReview for a commit whose LLM call already completed must
     * not pay twice. A crashed claim (NULL) stays reclaimable — same semantics as comments.
     */
    private void claimThenReview(GenerateReview command, java.util.function.Supplier<ReviewMaterial> material,
                                 ReconcileCall.Reconciliation reconciliation) {
        switch (idempotency.claim(command.reviewId(), ClaimSpace.of(command), llmKey(command))) {
            case CommentIdempotencyStore.Claim.AlreadyPosted already -> {
                reEmitPersistedResult(command, already.postedRef(), reconciliation.outcome());
                return;
            }
            case CommentIdempotencyStore.Claim.Post ignored -> { }
        }
        runReviewCall(command, material.get(), reconciliation);
    }

    /** {@link #LLM_KEY} for a first review; {@link #LLM_AFTER_PREFIX} and the prior head for a re-review. */
    static String llmKey(GenerateReview command) {
        PriorRun prior = command.priorRun();
        return prior == null || prior.headCommit() == null || prior.headCommit().isBlank()
                ? LLM_KEY : LLM_AFTER_PREFIX + prior.headCommit();
    }

    /**
     * The review call: prompt (with the prior-run exclusion list, if any) -> LLM -> parse -> drop still-open anchor
     * collisions -> persist-then-emit. Split out of generateReview for the method-length budget.
     */
    private void runReviewCall(GenerateReview command, ReviewMaterial material,
                               ReconcileCall.Reconciliation reconciliation) {
        WorkerLlmProvider.LlmClient client = material.client();
        ReviewDelta delta = ReviewDelta.of(material.interHead(), command.reviewRound(), command.priorRun(),
                material.diff().files());
        ReviewPromptBuilder.Built built = delta.reviewPrompt(command, new ReviewPromptBuilder.ReviewInput(material.pr(),
                material.diff().files(), material.context(), reconciliation.exclusions()), client.limits());
        Completion completion = PaidCalls.complete(promptLog.tap("review", client.provider()), client.params(),
                new PaidCalls.Call(built.prompt(), built.size()));

        ReconcileCall.ReconcileOutcome reconcile = reconciliation.outcome();
        ReviewResult parsed = ReviewClipping.apply(FindingsParser.parse(completion), built, reconcile);
        // Declined matches first, then the scope (PR artyomsv/code-spire#539): at the round limit the scope holds back
        // every new finding but a Blocker, and a repeat of a declined one must never count as held back.
        ReviewResult placed = reconcile == null ? parsed
                : ReconcileSteps.dropAnchorCollisions(parsed, reconcile.verdicts());
        ReviewResult result = delta.named(NewFindingScope.bound(DeclinedMatch.drop(placed,
                command.priorRun() == null ? null : command.priorRun().decided(), material.interHead()),
                NewFindingScope.scopeOf(material.interHead(), command.priorRun(), command.reviewRound()),
                command.reviewRound()));

        // Persist-then-emit (finding M2): marking first makes the paid call unrepeatable; the serialized (bounded)
        // result keeps redelivery re-emittable when a crash lands between the mark and the emit.
        idempotency.markPosted(command.reviewId(), ClaimSpace.of(command), llmKey(command), writeResult(result));
        results.emit(generated(command, result, reconcile));
    }

    /**
     * The answer to {@code command}, which names the command's run. A stored outcome's usage keeps the run that paid for
     * it, so a replay answers this run and is charged as the first one's call.
     */
    private static ReviewGenerated generated(GenerateReview command, ReviewResult result,
                                             ReconcileCall.ReconcileOutcome reconcile) {
        ReviewGenerated answer = reconcile == null
                ? new ReviewGenerated(command.reviewId(), command.prId(), command.commit(), result)
                : new ReviewGenerated(command.reviewId(), command.prId(), command.commit(),
                        result, reconcile.verdicts(), reconcile.usage());
        return answer.withRun(command.agents().run());
    }

    /**
     * Redelivery of a completed LLM call: never pay twice, but always converge —
     * the original emit may not have reached the broker, so ReviewGenerated is
     * re-emitted from the result persisted at markPosted time (downstream is
     * idempotent by reviewId/commit). Legacy rows predating the persisted
     * payload were only marked after a successful emit, so skipping is safe.
     */
    private void reEmitPersistedResult(GenerateReview command, String payload,
                                       ReconcileCall.ReconcileOutcome reconcile) {
        ReviewResult persisted = readResult(payload);
        if (persisted == null) {
            LOG.infof("Skipping GenerateReview for %s: LLM call already completed for %s",
                    command.reviewId(), command.commit());
            return;
        }
        LOG.infof("Re-emitting ReviewGenerated for %s from the persisted LLM result", command.reviewId());
        results.emit(generated(command, persisted, reconcile));
    }

    private String writeResult(ReviewResult result) {
        try {
            return mapper.writeValueAsString(result);
        } catch (JsonProcessingException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** @return the persisted result, or null when the row predates payload persistence. */
    private ReviewResult readResult(String payload) {
        try {
            return mapper.readValue(payload, ReviewResult.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    public void postComments(PostComments command) {
        new ReviewDelivery(this).postComments(command);
    }
}
