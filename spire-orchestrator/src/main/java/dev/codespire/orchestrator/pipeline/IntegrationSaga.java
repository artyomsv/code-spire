package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.AuthorReplied;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.event.IntegrationEvent.ManualCommandReceived;
import dev.codespire.contract.event.IntegrationEvent.PullRequestClosed;
import dev.codespire.contract.event.IntegrationEvent.PullRequestEventReceived;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.CommentCommands;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadLocation;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.provider.ProviderRegistry;
import dev.codespire.orchestrator.provider.ReviewProviderResolver;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.factory.FixRunDispatcher;
import dev.codespire.orchestrator.readmodel.FindingProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import dev.codespire.orchestrator.review.checks.ReviewStartGate;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.jboss.logging.Logger;
import org.jboss.logging.MDC;

/**
 * Reacts to ingress events (cs.integration): translates them into Record
 * commands for the aggregate and, when a run starts, the first Action command.
 */
@ApplicationScoped
public class IntegrationSaga {

    private static final Logger LOG = Logger.getLogger(IntegrationSaga.class);

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    TimelineBroadcaster timeline;

    @Inject
    CommandsEmitter commands;

    @Inject
    ReviewPolicy policy;

    @Inject
    ReviewProjection projection;

    @Inject
    FindingProjection findings;

    @Inject
    FixRunDispatcher fixRuns;

    @Inject
    dev.codespire.orchestrator.factory.FixPermissionService fixPermissions;

    @Inject
    dev.codespire.orchestrator.llm.ReviewRuns runs;

    @Inject
    ReviewThreadView threads;

    @Inject
    dev.codespire.orchestrator.repository.RepositoryAccounts repositoryAccounts;

    @Inject
    ReviewProviderResolver reviewProviders;

    @Inject
    WorkerCredentials workerCredentials;

    @Inject
    ConversationSaga conversation;

    @Inject
    ReviewRerunService rerunService;

    @Inject
    dev.codespire.orchestrator.review.run.ReviewRunCancellation reviewRunCancellation;

    @Inject ReviewStartGate reviewStart; // admits a run; starts it at once, or after checks (V121)

    @Inject ReplyDispatch replies; // files a planned reply, marks it answering (V122) and sends it

    /** Where the round count starts: a retarget starts it again (round-aware re-review slice 4). */
    @Inject
    dev.codespire.orchestrator.readmodel.ReviewRoundState roundState;

    @Incoming("integration-in")
    @Blocking // ordered (default): per-partition = per-review sequencing (CONTRACT §9, finding H3)
    public void on(IntegrationEvent event) {
        if (event == null) {
            return; // poison record already logged by the deserializer
        }
        // MDC (observability rule): the handler is @Blocking-synchronous, so
        // put/remove happen on the same worker thread.
        MDC.put("reviewId", reviewIdOf(event));
        try {
            timeline.record("integration", "RepositoryProvenanceMissing", reviewIdOf(event),
                    "Legacy ingress has no verified repository identity; redeliver through its registered webhook");
            // The legacy channel uses the dead-letter strategy: retain the accepted record for an
            // operator to redeliver through a verified edge, instead of acknowledging a silent loss.
            throw new IllegalStateException("Legacy ingress has no verified repository identity; redeliver through its registered webhook");
        } finally {
            MDC.remove("reviewId");
        }
    }

    public void onRepository(IntegrationEvent event, java.util.UUID repositoryId) {
        String reviewId = reviewIdOf(event);
        if (event instanceof PullRequestEventReceived e) {
            Optional<ScmProvider> provider = repositoryAccounts.resolve(repositoryId,
                    dev.codespire.orchestrator.provider.ProviderRole.REVIEWER);
            if (provider.isEmpty() || !(authorAllowed(provider.get().authors(), e.author())
                    || openedByFactory(repositoryId, e.author()))) {
                timeline.record("integration", "PullRequestSkipped", reviewId,
                        provider.isEmpty() ? "No usable reviewer account selected for repository " + repositoryId
                                : "Author is not in the selected account's allowlist");
                return;
            }
            if (!projection.claimRepository(reviewId, repositoryId, e.repo(), e.prId())) return;
        } else if (!projection.repositoryIdOf(reviewId).filter(repositoryId::equals).isPresent()) {
            timeline.record("integration", "RepositoryMappingMissing", reviewId,
                    "Pull request is not registered to this repository; register or repair its mapping first");
            return;
        }
        handle(event);
    }

    private void handle(IntegrationEvent event) {
        timeline.record("integration", event.getClass().getSimpleName(), reviewIdOf(event), "");
        // Ahead of the switch, so nothing an archived review owns is written on the way past — the
        // AuthorReplied branch below records a thread location before it consults any policy.
        String archivedId = archivedReviewIdOf(event);
        if (archivedId != null) {
            stopAtArchivedReview(archivedId, event);
            return;
        }
        switch (event) {
            case PullRequestEventReceived e -> onPullRequestEvent(e);
            case PullRequestClosed e -> {
                String reviewId = ReviewIds.reviewId(e.repo(), e.prId());
                boolean merged = e.reason() == CloseReason.MERGED;
                lifecycle.handle(reviewId, new RecordCommand.CancelReview(e.reason().name()));
                projection.setPrState(reviewId, merged ? "MERGED" : "CLOSED");
                // Safety net: a reply still marked "answering" when the pull request ends would keep its mark for
                // good, since no review run follows a close to reset it (production PR #456).
                projection.setAnswering(reviewId, false);
                // The badge alone left no record of WHEN the PR ended, or that it ended at all: the
                // event history stopped at ReviewCompleted while the header said MERGED. Only the
                // in-memory timeline saw it, so a restart erased even that.
                projection.appendEvent(reviewId, "integration", "PullRequestClosed",
                        merged ? "merged" : "closed (" + e.reason().name().toLowerCase(Locale.ROOT) + ")");
                // Its harness review runs stop too, a reply run on a completed review included (harness reviews,
                // step 4). A CancelRun per run, never a second CancelReview: the line above is the lifecycle's.
                reviewRunCancellation.close(reviewId);
            }
            case ManualCommandReceived e -> onManualCommand(e);
            case AuthorReplied e -> {
                if (isBotAuthored(e.reviewId(), e.author())) {
                    dropSelfLoop(e.reviewId(), "reply");
                } else {
                    // Where the thread sits, recorded even when policy declines to answer: it is a fact
                    // about the thread, not about the reply, and it is what lets the UI file an inline
                    // conversation at its line instead of under "General discussion".
                    if (e.location() != null) {
                        threads.markThreadLocation(e.reviewId(), e.threadRef(),
                                e.location().path(), e.location().line());
                    }
                    // The third observe read, and the reason all three live in this one file: the
                    // gap this closes existed because enforcement was scattered and one site was
                    // missed. A reply is the WIDEST of the paths — an @-mention makes it eligible
                    // regardless of thread ownership AND removes the turn cap, so the loss is
                    // unbounded where /review's was one call. It sits after markThreadLocation
                    // because where a thread sits is a fact about the thread, not an action taken.
                    if (policy.observeOnly()) {
                        timeline.record("integration", "FollowUpObserveOnly", e.reviewId(),
                                "reply not answered: the deployment is in observe-only mode");
                        LOG.infof("Not answering a reply on %s — observe-only mode", e.reviewId());
                        return;
                    }
                    conversation.planFollowUp(e).ifPresent(cmd -> replies.send(e, cmd));
                }
            }
            default -> LOG.debugf("No integration reaction for %s", event.getClass().getSimpleName());
        }
    }

    /**
     * The id of the archived review this event targets, or null when it is live, unknown, or the event
     * cannot reach a review at all — {@link #reviewIdOf} answers {@code ""} for exactly those.
     */
    private String archivedReviewIdOf(IntegrationEvent event) {
        String reviewId = reviewIdOf(event);
        return !reviewId.isEmpty() && projection.archived(reviewId) ? reviewId : null;
    }

    /**
     * An archived pull request is retired: no push, {@code /command}, reply or close acts on it again.
     * Retirement is a SPEND boundary — an author pushing a commit must not silently re-bill an operator
     * who archived the review to be done with it.
     *
     * <p>The close is gated too, and it is the one that would otherwise go unnoticed: it is the event
     * that writes {@code pr_state}, so without this an archived review's badge would still move on the
     * next merge and the frozen-state promise would be false.
     *
     * <p>Always leaves a timeline note. A decision to stay silent that nobody can see is how the
     * conversation turn cap read as a lost webhook for a whole live run.
     */
    private void stopAtArchivedReview(String reviewId, IntegrationEvent event) {
        String what = event.getClass().getSimpleName();
        timeline.record("integration", "ArchivedReviewSkipped", reviewId,
                what + " ignored — this review is archived");
        LOG.infof("Ignoring %s on %s — the review is archived, so the pull request is retired",
                what, reviewId);
        noticeTriggerOf(event).flatMap(trigger -> archivedNotice(reviewId, trigger))
                .ifPresent(commands::emit);
    }

    /** What the notice needs from the event that triggered it: where to post, and who asked. */
    private record NoticeTrigger(RepoRef repo, long prId, ThreadRef threadRef, Author author) {
    }

    /**
     * The events that mean a human is waiting for an answer, and where the notice belongs: inside the
     * thread a reply arrived in, else the top-level PR comment.
     *
     * <p>{@code PullRequestClosed} is absent, and this is an allowlist rather than a "not a close" test
     * so no event added later inherits the notice by default. The notice fires once EVER: spending it
     * on a close would leave whoever later asks a real question with silence.
     */
    private static Optional<NoticeTrigger> noticeTriggerOf(IntegrationEvent event) {
        return switch (event) {
            case AuthorReplied e -> Optional.of(new NoticeTrigger(e.repo(), e.prId(),
                    e.topLevel() ? null : e.threadRef(), e.author()));
            case ManualCommandReceived e ->
                    Optional.of(new NoticeTrigger(e.repo(), e.prId(), null, e.author()));
            case PullRequestEventReceived e ->
                    Optional.of(new NoticeTrigger(e.repo(), e.prId(), null, e.author()));
            default -> Optional.empty();
        };
    }

    /**
     * The notice command, or empty when the gate must stay silent. Three silences, each its own reason:
     *
     * <p>The bot's own posted notice echoes back as an {@code AuthorReplied}, so without the self-loop
     * check it would re-enter this gate and emit a command on every echo, forever.
     *
     * <p>An author outside the provider's allowlist is refused for the same reason {@code /review} is
     * (see {@link #onManualCommand}): a notice that answered any commenter would partly reverse a gate
     * that exists to stop unlisted authors making the bot act.
     *
     * <p>With no resolvable provider there is no credential to broker, and a credential-less command
     * reaches the worker's stub sink — which would consume the once-ever claim while posting nothing
     * real, spending the notice permanently and invisibly.
     */
    private Optional<ActionCommand> archivedNotice(String reviewId, NoticeTrigger trigger) {
        // Observe mode forbids comments outright and the notice IS a comment. Refused here rather
        // than at each trigger because all three converge on this one builder — and the archived
        // gate runs in handle() ahead of the whole switch, so no gate inside onManualCommand could
        // ever reach this path. Declining early does not burn the once-ever notice: the claim is
        // taken by the WORKER on posting, so it stays available for when the deployment goes active.
        if (policy.observeOnly()) {
            LOG.infof("No archived notice on %s — observe-only mode posts no comments", reviewId);
            return Optional.empty();
        }
        if (isBotAuthored(reviewId, trigger.author())) {
            LOG.debugf("No archived notice on %s — the trigger is the bot's own comment", reviewId);
            return Optional.empty();
        }
        Optional<ScmProvider> provider = reviewProviders.resolveForReview(reviewId);
        if (provider.isEmpty()) {
            LOG.infof("No archived notice on %s — no provider resolves, so nothing could be posted "
                    + "and the once-ever notice stays available", reviewId);
            return Optional.empty();
        }
        if (!authorAllowed(provider.get().authors(), trigger.author())) {
            LOG.infof("No archived notice on %s — author @%s is not in the provider allowlist",
                    reviewId, username(trigger.author()));
            return Optional.empty();
        }
        return Optional.of(new ActionCommand.NotifyArchived(reviewId, trigger.repo(), trigger.prId(),
                trigger.threadRef(), workerCredentials.pack(provider.get(), trigger.repo().workspace())));
    }

    /**
     * Manual commands retain the account's stable-ID policy, except /fix, whose repository override
     * and effective push decision is made in requestFix. Self-loop and observe-mode checks cover all
     * commands. In particular /review still needs its account policy because each rerun spends anew.
     */
    private void onManualCommand(ManualCommandReceived e) {
        String reviewId = reviewIdOf(e);
        if (isBotAuthored(reviewId, e.author())) {
            dropSelfLoop(reviewId, "/" + e.command());
            return;
        }
        // /fix has a separate repository policy; other commands keep the selected account list.
        if (!CommentCommands.FIX.equals(e.command()) && !authorAllowed(allowlistFor(reviewId), e.author())) {
            timeline.record("integration", "ManualCommandSkipped", reviewId,
                    "author not in the provider's allowlist: @" + username(e.author()));
            LOG.infof("Skipping /%s on %s — author @%s not in the provider allowlist",
                    e.command(), reviewId, username(e.author()));
            return;
        }
        // Keep observe mode ahead of command work, including remote permission reads for /fix.
        if (policy.observeOnly()) {
            timeline.record("integration", "ManualCommandObserveOnly", reviewId,
                    "/" + e.command() + " refused: the deployment is in observe-only mode");
            // The durable refusal remains inspectable after the in-memory timeline is lost.
            projection.appendEvent(reviewId, "integration", "ManualCommandObserveOnly",
                    "/" + e.command() + " refused — observe-only mode");
            LOG.infof("Refusing /%s on %s — observe-only mode", e.command(), reviewId);
            return;
        }
        // Normalized because a switch over null throws where the old equals-test simply fell through
        // to "no handler": a hand-crafted record must not cost a consumer a trip through cs.dlq.
        String command = e.command() == null ? "" : e.command();
        switch (command) {
            case CommentCommands.REVIEW -> triggerManualReview(e);
            case CommentCommands.FINDING -> raiseConversationFinding(reviewId, e);
            case CommentCommands.FIX -> requestFix(reviewId, e);
            default -> LOG.infof("Manual /%s command received — no handler", command);
        }
    }

    /**
     * A human asked for a finding to be fixed ({@code /fix}, FR-F27) — the M2 trigger that turns a
     * review finding into a factory run with no tracker in the loop.
     *
     * <p><b>The finding comes from the THREAD, not from the command's arguments.</b> That is what
     * makes this a complete task specification without anyone typing one: the thread already carries
     * repository, commit, file, line, severity and the reviewer's own message. It also means a
     * {@code /fix} with no thread has no target at all, which is refused rather than guessed —
     * guessing would dispatch a paid agent at whatever finding happened to be newest.
     *
     * <p><b>Refusals here are recorded, not yet spoken, and that is a gap rather than a design.</b>
     * {@code /finding}'s refusal emits {@link ActionCommand.RefuseFinding} and reaches the author;
     * there is no {@code RefuseFix} anywhere in the tree, so today a refused {@code /fix} produces a
     * timeline note, a durable review-history row and a log line — and silence on the pull request.
     * That silence is the symptom this project has already paid for twice (the conversation turn
     * cap, the archived notice), so it is not acceptable as an end state. The reply needs a new
     * {@code ActionCommand} member, a contract-snapshot update and a worker handler, all of which
     * are the dispatch slice's surface; it lands there. An earlier draft of this javadoc claimed the
     * refusals already spoke, which was the "a claim in module A about the behaviour of module B"
     * defect this project's own review notes name as one of the two most expensive to rediscover.
     *
     * <p>Note types follow {@code /finding}'s split rather than flattening it: {@code skipped:} when
     * a precondition means the command could not be evaluated at all, {@code refused:} when it was
     * understood and declined.
     *
     * <p>A registered review is required. Check the thread value before normalization because
     * ReviewThreadView binds it into its lookup immediately; missing input must be a refusal.
     *
     * <p><b>Dispatch itself is {@link FixRunDispatcher}'s, and the split is where the question
     * changes.</b> This method decides whether the command is ADMISSIBLE — who asked, is the review
     * registered, does the thread name an open finding it makes sense to fix — and that class
     * decides whether it is DISPATCHABLE and does it. Keeping the assembly out of here is not
     * tidiness: this saga is already past the project's size guideline with a debt entry saying so,
     * and the spend guard, the idempotency claim and the credential all belong beside the spend.
     */
    private void requestFix(String reviewId, ManualCommandReceived e) {
        if (!projection.registered(reviewId)) {
            skip(reviewId, "no registered review for this PR — open or update the pull request first");
            return;
        }
        // The VALUE, not only the reference. ThreadRef is a bare record over a String with no
        // validation, and every ingress builds one from Jackson's asText(), which answers "" for a
        // node that is not there -- so a blank one is reachable and a null-only check misses it.
        // It was refused four layers down, by findByThread matching nothing, with a message about
        // not being able to match the thread. That is now the key both fix caps count on and the
        // subject of the run id, so it is refused here where the reason is still legible.
        if (e.threadRef() == null || e.threadRef().value() == null || e.threadRef().value().isBlank()) {
            skip(reviewId, "/fix names the finding by the thread it is typed in — reply to the "
                    + "review comment for the finding you want fixed");
            return;
        }
        ThreadRef root = threads.rootOf(reviewId, e.threadRef());
        Optional<FindingProjection.TargetFinding> target = findings.findByThread(reviewId, root.value());
        if (target.isEmpty()) {
            // Deliberately does NOT say "there is no finding here", which would be false on Bitbucket.
            // That SCM threads by immediate parent and only the bot's own comments get a review_thread
            // row, so a /fix typed as a reply to another HUMAN's reply resolves to that reply's id and
            // matches nothing -- while the finding comment sits visibly a few comments up. rootOf's own
            // javadoc documents the gap and calls it "harmless for the anchor"; it is not harmless for
            // a message that asserts something about the reader's repository. Tracked in techdebt.
            refuse(reviewId, "I could not match this thread to a finding — reply directly to the review "
                    + "comment the finding was posted on");
            return;
        }
        FindingProjection.TargetFinding finding = target.get();
        if (finding.isResolved()) {
            refuse(reviewId, "that finding is already resolved, so a fix run would have nothing to do");
            return;
        }
        if (finding.isFromConversation()) {
            // FR-F27's premise is that a finding IS a complete task specification. A human-filed one
            // is not: its message and suggestion are NULL by design, so an agent would be handed a
            // severity, a path and a line. Refused here rather than left for the dispatch to discover,
            // because by then the target has been accepted and the only remaining options are paying
            // for a run on an empty spec or retracting an acceptance.
            refuse(reviewId, "that finding was filed from a discussion, so it carries no description a "
                    + "fix run could work from — describe it in a review comment instead");
            return;
        }
        dev.codespire.orchestrator.factory.FixAuthorization.Decision authorization = fixPermissions.authorize(
                projection.repositoryIdOf(reviewId).orElse(null), e.author() == null ? null : e.author().providerUserId());
        timeline.record("integration", "FixAuthorization", reviewId, authorization.reason().name());
        if (!authorization.allowed()) {
            refuse(reviewId, authorization.reason().name() + ": " + authorization.detail());
            return;
        }
        String what = describe(finding);
        // Recorded BEFORE the dispatch is attempted, and deliberately: this is the record of a human
        // asking for money to be spent on their behalf, and it must survive a dispatch that then
        // fails. The dispatch appends its own outcome below rather than replacing this one.
        timeline.record("integration", "FixRequested", reviewId, what);
        // Durable, because the timeline is a 500-entry in-memory ring lost on restart. Keyed to the
        // conversation ROOT, which is what lets the detail projection group this row with the thread
        // it belongs to.
        projection.appendEvent(reviewId, "integration", "FixRequested",
                "@" + username(e.author()) + " asked for a fix: " + what, root.value());
        LOG.infof("/fix on %s targets finding %d (%s)", reviewId, finding.id(), what);

        switch (fixRuns.dispatch(reviewId, e.repo(), root.value(), e.commentId(), finding)) {
            case FixRunDispatcher.Dispatched dispatched -> {
                timeline.record("integration", "FixDispatched", reviewId, dispatched.runId());
                projection.appendEvent(reviewId, "integration", "FixDispatched",
                        "fix run " + dispatched.runId() + " started for " + what, root.value());
            }
            // Recorded with the same two writes as a refusal from the gates above, because to the
            // author it IS one: they typed a command and it did not happen. The gates above use
            // refuse(), which is this pair plus the "refused:/fix" note type.
            case FixRunDispatcher.Refused refused -> refuse(reviewId, refused.why());
        }
    }

    /** Severity may be stored blank when a model omitted it, so it is not concatenated blindly. */
    private static String describe(FindingProjection.TargetFinding finding) {
        String severity = finding.severity() == null || finding.severity().isBlank()
                ? "finding" : finding.severity();
        return severity + " at " + finding.path() + ":" + finding.startLine();
    }

    /** A precondition means the command could not be evaluated at all. */
    private void skip(String reviewId, String why) {
        recordFixOutcome(reviewId, "skipped:/" + CommentCommands.FIX, why);
    }

    /** The command was understood and declined — what went wrong AND what to do instead. */
    private void refuse(String reviewId, String why) {
        recordFixOutcome(reviewId, "refused:/" + CommentCommands.FIX, why);
    }

    private void recordFixOutcome(String reviewId, String type, String why) {
        timeline.record("integration", type, reviewId, why);
        // Durable for the same reason the success path and the observe-mode gate are: the timeline is
        // in-memory and lost on restart, and this gate is downstream of the allowlist, so the "a
        // prober could grow the history without bound" argument that keeps the authorization refusal
        // in memory cannot reach here.
        projection.appendEvent(reviewId, "integration", type, why);
        LOG.infof("%s on %s — %s", type, reviewId, why);
    }

    /**
     * A human filed a finding from a discussion ({@code /finding}). No LLM call and no spend gate —
     * nothing is asked of the model, because a person already decided.
     *
     * <p>Normalized to the conversation root first. On an SCM that threads by immediate parent, a
     * command typed in a reply carries THAT reply's id, and keying the finding — or the confirmation
     * — off it would split one conversation across two refs and hide the anchor, which lives on the
     * root. Every sibling path in this saga normalizes for the same reason.
     *
     * <p>The refusal here SPEAKS, unlike the authorization refusal in {@link #onManualCommand}: an
     * authorized author who used the command where it cannot work is told how to use it. Silence is
     * the answer to a prober, not to a colleague.
     *
     * <p>Gated on {@link #registered} before either outcome is even resolved. An unregistered PR is
     * the dangerous case for BOTH outcomes — nothing else stops it: {@code archived} answers false
     * for a row that does not exist, and the provider resolves by workspace when the review has no
     * stored type, so the command clears every gate ahead of it. {@code Filed} needed the check
     * because the read model would drop the finding with a WARN while the aggregate kept the comment
     * id, making a later registration-plus-redelivery an idempotent no-op — but {@code Refused}
     * writes nothing to the aggregate or the read model at all, so a check placed only on the Filed
     * path (as this used to be) left the refusal replying on a PR that was never registered, into
     * whatever thread {@code review_thread} happened to carry (that table has no FK to
     * {@code review_status}). Checking once, here, covers both.
     */
    private void raiseConversationFinding(String reviewId, ManualCommandReceived e) {
        if (!projection.registered(reviewId)) {
            timeline.record("integration", "skipped:/" + CommentCommands.FINDING, reviewId,
                    "no registered review for this PR — open/update it first");
            LOG.infof("Skipping /%s on %s — no registered review for this PR",
                    CommentCommands.FINDING, reviewId);
            return;
        }
        ThreadRef root = e.threadRef() == null ? null : threads.rootOf(reviewId, e.threadRef());
        // Only consulted when the event carried no location of its own — not every provider reports
        // one on every comment surface.
        ThreadLocation stored = root == null ? null : threads.locationOf(reviewId, root);
        switch (ConversationFindings.resolve(e, stored)) {
            case ConversationFindings.Refused r -> refuseConversationFinding(reviewId, e, root, r);
            case ConversationFindings.Filed f -> fileConversationFinding(reviewId, e, root, f);
        }
    }

    /**
     * Always timeline-only; SPEAKS in the thread too when there is one to speak into.
     *
     * <p>{@code root} is null exactly when the event itself carried no thread — a plain top-level PR
     * comment, on every provider. GitHub routes BOTH a genuinely top-level comment and a reply to the
     * bot's own summary comment through this same {@code null} (its {@code issue_comment} webhook
     * carries no thread concept), so without a fallback {@code /finding} typed either way on GitHub
     * produced no reply at all — the exact silence this project has twice shipped and learned to stop
     * shipping. {@link ConversationSaga#resolveThread} already routes a top-level reply to the
     * review's posted summary thread for this reason; this mirrors it, so the refusal lands wherever
     * a follow-up answer would have. Only when nothing has been posted yet is there truly nowhere to
     * reply, and the timeline stays the only record.
     */
    private void refuseConversationFinding(String reviewId, ManualCommandReceived e, ThreadRef root,
                                           ConversationFindings.Refused refusal) {
        timeline.record("integration", "refused:/" + CommentCommands.FINDING, reviewId,
                refusal.replyText());
        LOG.infof("Refused /%s on %s — no line to anchor to (thread=%s)", CommentCommands.FINDING,
                reviewId, e.threadRef() == null ? "none" : e.threadRef().value());
        ThreadRef target = root != null ? root : summaryThreadOf(reviewId).orElse(null);
        if (target == null) {
            return;
        }
        Optional<ScmProvider> provider = reviewProviders.resolveForReview(reviewId);
        if (provider.isEmpty()) {
            LOG.infof("Refused /%s on %s but posted no reply — no provider resolves, so there is no "
                    + "credential to post with", CommentCommands.FINDING, reviewId);
            return;
        }
        commands.emit(new ActionCommand.RefuseFinding(reviewId, e.repo(), e.prId(), target,
                workerCredentials.pack(provider.get(), e.repo().workspace())));
    }

    /** The review's posted summary comment, as a {@link ThreadRef} — the same fallback target
     *  {@link ConversationSaga#resolveThread} uses for a top-level reply. */
    private Optional<ThreadRef> summaryThreadOf(String reviewId) {
        return projection.summaryRefOf(reviewId).map(ThreadRef::new);
    }

    /**
     * Project, THEN append — the reverse of every other write in this saga, and the reversal is the
     * point.
     *
     * <p>This is the only path here where the read model is the finding's SOLE home: the domain event
     * deliberately carries anchor and severity but not the message, which may quote source code
     * (DATA-MODEL §5), so nothing can rebuild the finding from the log. Appending first meant a
     * transient fault on the projection write dead-lettered the message with the triggering comment
     * already in {@code raisedFindingComments} — the replay then found the aggregate saying "already
     * raised", returned here, and the human's finding was gone for good. Reordering makes the worst
     * case "no confirmation posted" instead of "finding destroyed", and costs nothing, because the
     * projection write is idempotent by construction ({@code dedupeByAnchor} collapses the anchor and
     * {@code mergeMessages} deduplicates constituents).
     *
     * <p>Which is why the aggregate is CONSULTED before the projection write and commanded after. A
     * completed round drops a resolved conversation finding from the baseline, so a late replay —
     * a DLQ replay is an operator action and can arrive hours later — would otherwise resurrect it.
     * The pre-check in {@link #canFileConversationFinding} is therefore the operative guard on a
     * redelivery, and it is safe to read-then-act on because everything is keyed by reviewId and
     * dispatch is per-partition ordered, so one consumer owns this review.
     *
     * <p>{@code handle}'s own empty answer is the BACKSTOP, and it is kept for the one window the
     * pre-check cannot cover: a consumer-group rebalance, where a revoked consumer's in-flight
     * message can overlap the new owner's replay of the same offset. Two threads can both pass the
     * pre-check there, and only the event store's optimistic concurrency and this empty answer keep
     * the confirmation from being posted twice.
     */
    private void fileConversationFinding(String reviewId, ManualCommandReceived e, ThreadRef root,
                                         ConversationFindings.Filed f) {
        if (!canFileConversationFinding(reviewId, e)) {
            return;
        }
        // The message goes to the encrypted read model and is never logged (DATA-MODEL §5).
        projection.addConversationFinding(reviewId, root.value(), f.path(), f.line(), f.severity(),
                f.message());
        // ...and into the P4 corpus, which is the half that was missing. review_finding carries an
        // origin column and V36 documents 'conversation' as one of its two values, but nothing wrote
        // such a row: analytics under-counted against review_status.findings_count, and a finding a
        // human filed by hand -- the most deliberate signal the system receives -- was the one kind
        // it never learned from.
        findings.recordConversationFinding(reviewId, runs.roundOrUnknown(reviewId),
                new dev.codespire.orchestrator.readmodel.ConversationFinding(
                        lifecycle.currentState(reviewId).currentCommit(), f.path(), f.line(),
                        f.severity().name(), root.value()));
        List<DomainEvent> appended = lifecycle.handle(reviewId,
                new RecordCommand.RaiseConversationFinding(root, f.path(), f.line(), f.severity(),
                        f.message(), e.commentId()));
        if (appended.isEmpty()) {
            LOG.infof("Ignoring redelivered /%s on %s — its comment already raised a finding",
                    CommentCommands.FINDING, reviewId);
            return;
        }
        confirmFinding(reviewId, e, root, f);
    }

    /**
     * The redelivery guard for the {@code Filed} outcome, run after {@link #raiseConversationFinding}
     * has already refused an unregistered PR ahead of the Filed/Refused split.
     */
    private boolean canFileConversationFinding(String reviewId, ManualCommandReceived e) {
        // Null-guarded: raisedFindingComments() is an immutable Set, whose contains(null) throws
        // rather than answering false. Unreachable from a real ingress today, but the 5-arg
        // ManualCommandReceived convenience constructor leaves commentId constructible as null.
        if (e.commentId() != null && lifecycle.currentState(reviewId).raisedFindingComments().contains(e.commentId())) {
            LOG.infof("Ignoring redelivered /%s on %s — its comment already raised a finding",
                    CommentCommands.FINDING, reviewId);
            return false;
        }
        return true;
    }

    /**
     * Tell the thread the finding was filed, and at what. Fixed text, so it carries no LLM credential.
     *
     * <p>With no resolvable provider there is nothing to broker, and a credential-less command reaches
     * the worker's stub sink — it would consume the worker's claim while posting nothing real. The
     * finding itself is already filed and visible on the dashboard either way.
     */
    private void confirmFinding(String reviewId, ManualCommandReceived e, ThreadRef root,
                                ConversationFindings.Filed f) {
        Optional<ScmProvider> provider = reviewProviders.resolveForReview(reviewId);
        if (provider.isEmpty()) {
            LOG.infof("Filed a /%s on %s but posted no confirmation — no provider resolves, so there "
                    + "is no credential to post with", CommentCommands.FINDING, reviewId);
            return;
        }
        commands.emit(new ActionCommand.ConfirmFinding(reviewId, e.repo(), e.prId(), root,
                e.commentId(), f.severity(), f.path(), f.line(),
                workerCredentials.pack(provider.get(), e.repo().workspace())));
    }

    private List<String> allowlistFor(String reviewId) {
        return reviewProviders.resolveForReview(reviewId).map(ScmProvider::authors).orElse(List.of());
    }

    private void dropSelfLoop(String reviewId, String what) {
        timeline.record("integration", "SelfLoopDropped", reviewId, "bot-authored " + what + " ignored");
        LOG.debugf("Dropping bot-authored %s (self-loop guard) on %s", what, reviewId);
    }

    /** A /review PR comment forces a re-review of the PR's last-known commit (FR-12). */
    private void triggerManualReview(ManualCommandReceived e) {
        String reviewId = reviewIdOf(e);
        try {
            boolean started = rerunService.rerun(e.repo().workspace(), e.repo().slug(), e.prId());
            projection.appendEvent(reviewId, "integration", "ManualReview",
                    started ? "/review by @" + e.author().username() : "/review refused (already running)");
        } catch (jakarta.ws.rs.NotFoundException unknown) {
            timeline.record("integration", "skipped:/review", reviewId,
                    "no registered review for this PR — open/update it first");
        } catch (jakarta.ws.rs.ClientErrorException refused) {
            // A merged or closed pull request (the re-run's 409): a reason, never a failed message.
            timeline.record("integration", "skipped:/review", reviewId,
                    String.valueOf(refused.getResponse().getEntity()));
        }
    }

    /**
     * Self-loop guard (ADR-013): true when a comment-derived event was authored by
     * the review's registered bot. Moved here from the gateway ingress — the bot
     * account id lives in the provider registry (whoami-resolved), which only the
     * orchestrator can read, so the internet-facing gateway holds no identity.
     * Resolves by the review's stored SCM type so a workspace name shared across
     * SCMs still checks the RIGHT bot (not the oldest provider on that workspace).
     */
    private boolean isBotAuthored(String reviewId, Author author) {
        if (author == null || author.providerUserId() == null || author.providerUserId().isBlank()) {
            return false;
        }
        return reviewProviders.resolveForReview(reviewId)
                .map(p -> author.providerUserId().equals(p.botAccountId()))
                .orElse(false);
    }

    private void onPullRequestEvent(PullRequestEventReceived e) {
        String reviewId = ReviewIds.reviewId(e.repo(), e.prId());
        String commit = e.headCommit();

        // Only PRs from a registered provider are reviewed, resolved through the review's repository mapping.
        Optional<ScmProvider> provider = reviewProviders.resolveForReview(reviewId);
        if (provider.isEmpty()) {
            timeline.record("integration", "PullRequestSkipped", reviewId,
                    "no provider registered for workspace " + e.repo().workspace());
            LOG.infof("Skipping %s — no provider registered for workspace %s", reviewId, e.repo().workspace());
            return;
        }

        // Allowlist gate (per-provider): unlisted authors never get touched — except the repository's own
        // factory account, whose pull requests the routing gate already admitted (openedByFactory).
        if (!authorAllowed(provider.get().authors(), e.author())
                && !projection.repositoryIdOf(reviewId).map(id -> openedByFactory(id, e.author())).orElse(false)) {
            timeline.record("integration", "PullRequestSkipped", reviewId,
                    "author not in the provider's allowlist: @" + username(e));
            LOG.infof("Skipping %s — author @%s not in the provider allowlist", reviewId, username(e));
            return;
        }

        boolean observe = policy.observeOnly();
        // Ask the aggregate FIRST, so the read model only ever claims a run that is actually starting. Observe-only must
        // not advance the aggregate at all: ReviewRequested here would lock the review into REVIEWING, so a later active
        // registration of the same commit would find it "already requested" and never dispatch FetchDiff (V121: gate).
        boolean retargeted = !observe && retargeted(reviewId, e.targetBranch());
        String trigger = retargeted ? RecordCommand.RequestReview.TRIGGER_RETARGET : e.action().name();
        ReviewStartGate.Admission admission = new ReviewStartGate.Admission(reviewId,
                new RecordCommand.RequestReview(commit, trigger, false), !Boolean.FALSE.equals(e.fromFork()));
        Optional<ReviewStartGate.AcceptedRun> run = observe ? Optional.empty() : reviewStart.admit(admission);
        boolean started = run.isPresent();

        // Make the review visible on the dashboard whether or not any work runs — but a re-delivered
        // event for a commit the aggregate has already reviewed only refreshes the PR metadata. Claiming
        // "reviewing" there would overwrite the finished outcome, and because no run starts, nothing
        // would ever move it on again (a permanent "reviewing" with no command on the bus).
        if (observe) {
            projection.registerHeader(reviewId, e.repo(), e.prId(), e.title(), username(e), authorId(e),
                    e.sourceBranch(), e.targetBranch(), commit, e.htmlUrl(), provider.get().type(),
                    "observed", ReviewProjection.STAGE_RECEIVED);
        } else if (started) { // never over a header a later round wrote (V121)
            projection.registerRunHeader(new ReviewProjection.RunHeader(reviewId, run.orElseThrow().round(), e.repo(),
                    e.prId(), e.title(), username(e), authorId(e), e.sourceBranch(), e.targetBranch(), commit,
                    e.htmlUrl(), provider.get().type()));
        } else {
            projection.refreshHeader(reviewId, e.repo(), e.prId(), e.title(), username(e), authorId(e),
                    e.sourceBranch(), e.targetBranch(), commit, e.htmlUrl(), provider.get().type());
        }
        projection.appendEvent(reviewId, "integration", "PullRequestEventReceived",
                e.action().name().toLowerCase(Locale.ROOT) + " · head " + commit);
        projection.setPrState(reviewId, "OPEN");
        // Written on EVERY event, not only the first, and after all three header branches so it lands
        // whatever the mode did. A pull request cannot change from a fork to a branch one, so this
        // never flips in practice — but a row that predates V55 defaults to false, and refreshing it
        // from the event is what replaces that default with the answer rather than leaving a guess
        // behind for the branch-mode gate to trust.
        // Unknown (a manual registration) writes nothing: NULL stays untrusted, and a false would trust a fork.
        if (e.fromFork() != null) projection.setFromFork(reviewId, e.fromFork());

        if (observe) {
            timeline.record("domain", "ReviewObserved", reviewId,
                    "observe-only: registered, no review run");
            projection.appendEvent(reviewId, "domain", "ReviewObserved", "observe-only: registered, no review run");
            projection.setNote(reviewId, "Observe-only mode — registered, no review run.");
            LOG.infof("Observe-only: registered %s, no review started", reviewId);
            return;
        }
        // After the header write (the row exists) and before the run starts. A retarget resets whether or not a run was
        // admitted: a target change with no push (Bitbucket's pullrequest:updated) is declined, and its reset must still
        // make the next push a full review.
        startRoundCount(reviewId, e.targetBranch(), retargeted);
        if (!started) {
            LOG.infof("Re-delivered event for %s at commit %s — already reviewed, no new run", reviewId, commit);
            return;
        }

        reviewStart.begin(new ActionCommand.FetchDiff(reviewId, e.repo(), e.prId(), commit,
                workerCredentials.pack(provider.get(), e.repo().workspace()), !Boolean.FALSE.equals(e.fromFork())), run.orElseThrow());
    }

    /**
     * Whether the pull request's target branch changed since its round count started (round-aware re-review slice 4).
     * Compared with the branch recorded at the first admitted run or the last reset, never with {@code dest_branch},
     * which every webhook refreshes. Unknown on either side is no change; a read that fails is no change, logged.
     */
    private boolean retargeted(String reviewId, String targetBranch) {
        if (targetBranch == null || targetBranch.isBlank()) {
            return false;
        }
        try {
            return roundState.targetBranchOf(reviewId).filter(b -> !b.isBlank())
                    .map(recorded -> !recorded.equals(targetBranch)).orElse(false);
        } catch (RuntimeException unreadable) { // the round count is an aid; it never stops a review
            LOG.errorf(unreadable, "Could not read the round target branch of %s -- a retarget is not seen", reviewId);
            return false;
        }
    }

    /** Starts the round count again on a retarget, else records the branch the first time; a failure is logged. */
    private void startRoundCount(String reviewId, String targetBranch, boolean retargeted) {
        if (targetBranch == null || targetBranch.isBlank()) {
            return;
        }
        try {
            if (retargeted) {
                roundState.resetRounds(reviewId, targetBranch);
                LOG.infof("The target branch of %s changed to %s -- the round count starts again", reviewId, targetBranch);
            } else {
                roundState.recordTargetBranch(reviewId, targetBranch);
            }
        } catch (RuntimeException unwritable) { // the round count is an aid; it never stops a review
            LOG.errorf(unwritable, "Could not write the round target branch of %s", reviewId);
        }
    }

    /**
     * A pull request the repository's own factory account opened is always reviewed. The allowlist decides
     * whose pull requests the review spend covers; a factory pull request was admitted through its work
     * item's own gates, and the item's review step waits for this very review — skipped, it waited for
     * ever (item #41, 2026-10-08). Matched on the stable provider id, never on a handle, so a person
     * named like the bot is still subject to the allowlist.
     */
    private boolean openedByFactory(java.util.UUID repositoryId, Author author) {
        return PullRequestAuthors.openedByFactory(repositoryAccounts, repositoryId, author);
    }

    /** An empty provider allowlist reviews everyone; else match only the stable account id. */
    private static boolean authorAllowed(List<String> allowlist, Author author) {
        return PullRequestAuthors.allowlisted(allowlist, author);
    }

    private static String username(PullRequestEventReceived e) {
        return username(e.author());
    }

    private static String username(Author author) {
        return author == null ? "unknown" : author.username();
    }

    private static String authorId(PullRequestEventReceived e) {
        return e.author() == null ? "" : e.author().providerUserId();
    }

    private String reviewIdOf(IntegrationEvent event) {
        return switch (event) {
            case PullRequestEventReceived e -> ReviewIds.reviewId(e.repo(), e.prId());
            case PullRequestClosed e -> ReviewIds.reviewId(e.repo(), e.prId());
            case ManualCommandReceived e -> ReviewIds.reviewId(e.repo(), e.prId());
            case AuthorReplied e -> e.reviewId();
            default -> "";
        };
    }
}
