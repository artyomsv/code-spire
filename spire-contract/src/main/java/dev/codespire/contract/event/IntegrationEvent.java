package dev.codespire.contract.event;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import dev.codespire.contract.review.CodeReferences;
import dev.codespire.contract.review.ContextContribution;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.LinkSource;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadLocation;
import dev.codespire.contract.scm.ThreadRef;

import java.util.List;
import java.util.Set;

/**
 * Integration events cross a system boundary: ingress from the SCM, worker
 * results, egress confirmations (CONTRACT §4, ADR-010). They are NOT appended
 * to aggregate streams — sagas translate them into Record commands.
 *
 * <p>The {@code type} discriminator is the Kafka wire format (cs.integration /
 * cs.results, CONTRACT §9); renaming a subtype is a breaking wire change and
 * follows the eventVersion/upcaster rule (CONTRACT §11).
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        // explicit names: nested records would otherwise get "Outer$Inner" ids
        @JsonSubTypes.Type(value = IntegrationEvent.PullRequestEventReceived.class, name = "PullRequestEventReceived"),
        @JsonSubTypes.Type(value = IntegrationEvent.PullRequestClosed.class, name = "PullRequestClosed"),
        @JsonSubTypes.Type(value = IntegrationEvent.ManualCommandReceived.class, name = "ManualCommandReceived"),
        @JsonSubTypes.Type(value = IntegrationEvent.AuthorReplied.class, name = "AuthorReplied"),
        @JsonSubTypes.Type(value = IntegrationEvent.PushReceived.class, name = "PushReceived"),
        @JsonSubTypes.Type(value = IntegrationEvent.RepositoryActivity.class, name = "RepositoryActivity"),
        @JsonSubTypes.Type(value = IntegrationEvent.ChecksChanged.class, name = "ChecksChanged"),
        @JsonSubTypes.Type(value = IntegrationEvent.DiffFetched.class, name = "DiffFetched"),
        @JsonSubTypes.Type(value = IntegrationEvent.ContextRequested.class, name = "ContextRequested"),
        @JsonSubTypes.Type(value = IntegrationEvent.ContextContributed.class, name = "ContextContributed"),
        @JsonSubTypes.Type(value = IntegrationEvent.ContextAssembled.class, name = "ContextAssembled"),
        @JsonSubTypes.Type(value = IntegrationEvent.ReviewGenerated.class, name = "ReviewGenerated"),
        @JsonSubTypes.Type(value = IntegrationEvent.FindingsVerified.class, name = "FindingsVerified"),
        @JsonSubTypes.Type(value = IntegrationEvent.AgentsPlanned.class, name = "AgentsPlanned"),
        @JsonSubTypes.Type(value = IntegrationEvent.AgentReviewGenerated.class, name = "AgentReviewGenerated"),
        @JsonSubTypes.Type(value = IntegrationEvent.FindingsMerged.class, name = "FindingsMerged"),
        @JsonSubTypes.Type(value = IntegrationEvent.ReviewFailed.class, name = "ReviewFailed"),
        @JsonSubTypes.Type(value = IntegrationEvent.PostProgress.class, name = "PostProgress"),
        @JsonSubTypes.Type(value = IntegrationEvent.CommentsPosted.class, name = "CommentsPosted"),
        @JsonSubTypes.Type(value = IntegrationEvent.FollowUpGenerated.class, name = "FollowUpGenerated"),
        @JsonSubTypes.Type(value = IntegrationEvent.FollowUpPosted.class, name = "FollowUpPosted"),
        @JsonSubTypes.Type(value = IntegrationEvent.FollowUpDeclined.class, name = "FollowUpDeclined"),
        @JsonSubTypes.Type(value = IntegrationEvent.TurnCapNotified.class, name = "TurnCapNotified"),
        @JsonSubTypes.Type(value = IntegrationEvent.ArchivedNotified.class, name = "ArchivedNotified"),
        @JsonSubTypes.Type(value = IntegrationEvent.FindingConfirmed.class, name = "FindingConfirmed"),
        @JsonSubTypes.Type(value = IntegrationEvent.FindingRefused.class, name = "FindingRefused"),
        @JsonSubTypes.Type(value = IntegrationEvent.HarnessReviewPrepared.class, name = "HarnessReviewPrepared"),
        @JsonSubTypes.Type(value = IntegrationEvent.HarnessReviewGenerated.class, name = "HarnessReviewGenerated"),
        @JsonSubTypes.Type(value = IntegrationEvent.HarnessReviewFailed.class, name = "HarnessReviewFailed"),
        @JsonSubTypes.Type(value = IntegrationEvent.HarnessReplyPrepared.class, name = "HarnessReplyPrepared"),
        @JsonSubTypes.Type(value = IntegrationEvent.ChecksFailedLabelled.class, name = "ChecksFailedLabelled")
})
public sealed interface IntegrationEvent {

    enum PrAction { OPENED, UPDATED }

    enum CloseReason { MERGED, DECLINED }

    /** Signed actor id for authorization; only a merge has a merger id. {@code command}: a comment's {@code /word} or null. */
    record RepositoryActivity(RepoRef repo, String kind, String actorId, String branch, String head, long prId,
                              String reviewId, String commentId, boolean fixCommand, String mergedBy,
                              ActivityAttribution attribution, ActivityCommand command) implements IntegrationEvent {
        public RepositoryActivity(RepoRef repo, String kind, String actorId, String branch, String head, long prId,
                                  String reviewId, String commentId, boolean fixCommand, String mergedBy,
                                  ActivityAttribution attribution) {
            this(repo, kind, actorId, branch, head, prId, reviewId, commentId, fixCommand, mergedBy, attribution, null);
        }

        public RepositoryActivity(RepoRef repo, String kind, String actorId, String branch, String head, long prId,
                                  String reviewId, String commentId, boolean fixCommand) {
            this(repo, kind, actorId, branch, head, prId, reviewId, commentId, fixCommand, null);
        }

        public RepositoryActivity(RepoRef repo, String kind, String actorId, String branch, String head, long prId,
                                  String reviewId, String commentId, boolean fixCommand, String mergedBy) {
            this(repo, kind, actorId, branch, head, prId, reviewId, commentId, fixCommand, mergedBy, null);
        }

        public RepositoryActivity withMergedBy(String value) {
            return new RepositoryActivity(repo, kind, actorId, branch, head, prId, reviewId, commentId, fixCommand,
                    value, attribution, command);
        }

        public RepositoryActivity withAttribution(ActivityAttribution value) {
            return new RepositoryActivity(repo, kind, actorId, branch, head, prId, reviewId, commentId, fixCommand,
                    mergedBy, value, command);
        }

        public RepositoryActivity withCommand(ActivityCommand value) {
            return new RepositoryActivity(repo, kind, actorId, branch, head, prId, reviewId, commentId, fixCommand,
                    mergedBy, attribution, value);
        }
    }

    // --- ingress (produced by spire-gateway / ScmIngress) ---

    /**
     * providerType disambiguates workspaces across forges. Older records use workspace-only resolution.
     * fromFork compares head and base repositories. Only an explicit false permits existing-branch fixes
     * in the base repository (ADR-040). Unknown provenance from manual or legacy events never overwrites
     * webhook evidence. The gateway tests all three providers' mappings.
     */
    record PullRequestEventReceived(RepoRef repo, long prId, PrAction action,
                                    String title, String description,
                                    String sourceBranch, String targetBranch,
                                    String headCommit, Author author,
                                    String htmlUrl, String providerType, Boolean fromFork)
            implements IntegrationEvent {

        /**
         * The wither that rebuilds the record with another provenance. A component added to a wire record is silently
         * dropped at every rebuild site, since convenience constructors stay valid; it is enumerated once, here, as
         * {@code RunFinished} does in {@code withTruncated} and {@code withFindings}.
         */
        public PullRequestEventReceived withFromFork(Boolean fromFork) {
            return new PullRequestEventReceived(repo, prId, action, title, description, sourceBranch,
                    targetBranch, headCommit, author, htmlUrl, providerType, fromFork);
        }
    }

    /** Triggers the cancel saga (ADR-013). {@code found} is null for a webhook's close, and in every older message. */
    record PullRequestClosed(RepoRef repo, long prId, CloseReason reason, FoundClose found) implements IntegrationEvent {
        public PullRequestClosed(RepoRef repo, long prId, CloseReason reason) {
            this(repo, prId, reason, null);
        }
    }

    /**
     * A {@code /command} typed on a pull request.
     *
     * <p>{@code threadRef} and {@code location} are the thread the command was typed in, when it was
     * typed in one — null for a top-level comment, which is every command that existed before
     * {@code /finding}. They are carried because a command that acts on a thread cannot find its
     * thread otherwise: two of the three ingresses used to check for {@code /} before computing
     * either, and discarded the context the command needed.
     *
     * <p>{@code commentId} is the id of the comment that carried the command — the idempotency key
     * for commands that act more than once on one thread.
     */
    record ManualCommandReceived(RepoRef repo, long prId, String command, String args,
                                 Author author, ThreadRef threadRef, ThreadLocation location,
                                 String commentId) implements IntegrationEvent {

        // Without thread context: a top-level command, as every call site and record from before /finding.
        public ManualCommandReceived(RepoRef repo, long prId, String command, String args, Author author) {
            this(repo, prId, command, args, author, null, null, null);
        }
    }

    /**
     * A human's reply on a review conversation.
     *
     * <p>{@code topLevel} marks a plain PR (issue) comment, answered in the review's summary comment as its
     * conversation "thread"; {@code false} (the shorter ctors' default) is an inline review-comment reply.
     * {@code mentions} is who the comment @-mentioned, as identities the ingress extracted: each SCM writes a mention
     * in its own syntax, and callers never learn which. {@code location} is where in the diff the thread sits, when
     * the provider says (null for a summary or top-level comment); without it an inline thread cannot be told from a
     * general one, and a reply on a flagged line cannot be tied to its finding.
     */
    record AuthorReplied(RepoRef repo, long prId, String reviewId, ThreadRef threadRef,
                         String commentId, String text, Author author,
                         boolean topLevel, List<String> mentions,
                         ThreadLocation location) implements IntegrationEvent {

        public AuthorReplied {
            mentions = mentions == null ? List.of() : List.copyOf(mentions);
        }

        public AuthorReplied(RepoRef repo, long prId, String reviewId, ThreadRef threadRef,
                             String commentId, String text, Author author,
                             boolean topLevel, List<String> mentions) {
            this(repo, prId, reviewId, threadRef, commentId, text, author, topLevel, mentions, null);
        }

        public AuthorReplied(RepoRef repo, long prId, String reviewId, ThreadRef threadRef,
                             String commentId, String text, Author author, boolean topLevel) {
            this(repo, prId, reviewId, threadRef, commentId, text, author, topLevel, List.of(), null);
        }

        public AuthorReplied(RepoRef repo, long prId, String reviewId, ThreadRef threadRef,
                             String commentId, String text, Author author) {
            this(repo, prId, reviewId, threadRef, commentId, text, author, false, List.of(), null);
        }
    }

    /** P3: feeds the RAG indexer. */
    record PushReceived(RepoRef repo, String ref, List<String> commits) implements IntegrationEvent {
        public PushReceived {
            commits = commits == null ? null : List.copyOf(commits);
        }
    }

    /** Review waits for CI: a commit's checks changed on the forge. It only wakes a waiting review; a read decides. */
    record ChecksChanged(RepoRef repo, String headCommit) implements IntegrationEvent {
    }

    // --- worker results ---

    /**
     * METADATA ONLY — no diff content (ADR-011); content is re-fetched by commit at generate time.
     *
     * <p>{@code references} are the candidate context references found in the PR's own title, branch
     * and description when the diff was fetched, threaded into {@code GatherContext} so the context
     * providers can resolve what they recognise. One neutral set: each registered
     * {@link dev.codespire.contract.port.ContextReferenceSource} contributes the shapes it knows, and
     * every entry is a recall-favouring candidate that a provider narrows later.
     *
     * <p>{@code repoRules} is the repository's own {@code .codespire} review rules, read at diff-fetch
     * from the PR's TARGET branch (see {@code DiffSource.fetchTextFileOnBranch}) and carried here so
     * the context aggregator needs no SCM credential of its own. Null when the repo has no rules file,
     * which is the normal case. Nullable by design: events serialized before this field existed
     * deserialize with it absent.
     *
     * <p>{@code codeReferences} is the changed paths and identifiers the diff itself yields (see
     * {@link CodeReferences}), kept apart from {@code references} for the reasons documented there.
     * {@link CodeReferences#empty()} for events serialized before this field existed.
     *
     * <p>{@code linkSources} says who wrote each link (step 8b), sent only for an untrusted pull request: the
     * orchestrator keeps the links of authors with push access. Empty for a same-repository pull request and for
     * every event serialized before this field existed, which an untrusted review reads as "no trusted link".
     *
     * <p>{@code run} is the review round whose command this answers: an earlier one is dropped. Null from an older worker.
     */
    record DiffFetched(String reviewId, long prId, String commit, int changedFiles,
                       List<String> languages, long sizeBytes, boolean truncated,
                       Set<String> references, String repoRules,
                       CodeReferences codeReferences, List<LinkSource> linkSources,
                       List<RuleFile> ruleFiles, List<ContextItem> ciContext, Integer run) implements IntegrationEvent {

        public DiffFetched {
            languages = languages == null ? null : List.copyOf(languages);
            references = references == null ? null : Set.copyOf(references);
            codeReferences = codeReferences == null ? CodeReferences.empty() : codeReferences;
            linkSources = LinkSource.boundedSources(linkSources);
            ruleFiles = ruleFiles == null ? List.of() : List.copyOf(ruleFiles);
            ciContext = ciContext == null ? List.of() : List.copyOf(ciContext);
        }

        // Without CI context — every construction site before increment 6a, and any replayed record.
        public DiffFetched(String reviewId, long prId, String commit, int changedFiles,
                           List<String> languages, long sizeBytes, boolean truncated,
                           Set<String> references, String repoRules, CodeReferences codeReferences,
                           List<LinkSource> linkSources, List<RuleFile> ruleFiles) {
            this(reviewId, prId, commit, changedFiles, languages, sizeBytes, truncated,
                    references, repoRules, codeReferences, linkSources, ruleFiles, List.of(), null);
        }

        /** This event as the answer to a round's command; every other component is carried over. */
        public DiffFetched withRun(Integer answeredRun) {
            return new DiffFetched(reviewId, prId, commit, changedFiles, languages, sizeBytes, truncated,
                    references, repoRules, codeReferences, linkSources, ruleFiles, ciContext, answeredRun);
        }

        /**
         * This event with the head commit's CI checks, failed-check log tails, code scanning alerts and the notes on
         * inputs not read, as context items (review quality increment 6a); every other component is carried over.
         */
        public DiffFetched withCiContext(List<ContextItem> items) {
            return new DiffFetched(reviewId, prId, commit, changedFiles, languages, sizeBytes, truncated,
                    references, repoRules, codeReferences, linkSources, ruleFiles, items, run);
        }

        // Without rule files — every construction site before increment 4a, and any replayed record.
        public DiffFetched(String reviewId, long prId, String commit, int changedFiles,
                           List<String> languages, long sizeBytes, boolean truncated,
                           Set<String> references, String repoRules, CodeReferences codeReferences,
                           List<LinkSource> linkSources) {
            this(reviewId, prId, commit, changedFiles, languages, sizeBytes, truncated,
                    references, repoRules, codeReferences, linkSources, List.of());
        }

        /**
         * This event with the given rule files ({@code .codespire} plus the selected {@code .codespire.d/} files,
         * read from the target branch); every other component is carried over.
         */
        public DiffFetched withRuleFiles(List<RuleFile> files) {
            return new DiffFetched(reviewId, prId, commit, changedFiles, languages, sizeBytes, truncated,
                    references, repoRules, codeReferences, linkSources, files, ciContext, run);
        }

        // Without link sources — a same-repository pull request, and any replayed record.
        public DiffFetched(String reviewId, long prId, String commit, int changedFiles,
                           List<String> languages, long sizeBytes, boolean truncated,
                           Set<String> references, String repoRules, CodeReferences codeReferences) {
            this(reviewId, prId, commit, changedFiles, languages, sizeBytes, truncated,
                    references, repoRules, codeReferences, List.of());
        }

        /** This event with the given link sources; every other component is carried over. */
        public DiffFetched withLinkSources(List<LinkSource> sources) {
            return new DiffFetched(reviewId, prId, commit, changedFiles, languages, sizeBytes, truncated,
                    references, repoRules, codeReferences, sources, ruleFiles, ciContext, run);
        }

        // Without code references — every existing construction site and any replayed record.
        public DiffFetched(String reviewId, long prId, String commit, int changedFiles,
                           List<String> languages, long sizeBytes, boolean truncated,
                           Set<String> references, String repoRules) {
            this(reviewId, prId, commit, changedFiles, languages, sizeBytes, truncated,
                    references, repoRules, CodeReferences.empty());
        }
    }

    /** Fan-out signal each ContextProvider subscribes to (CONTRACT §8). */
    record ContextRequested(ContextRequest request) implements IntegrationEvent {
    }

    record ContextContributed(String reviewId, ContextContribution contribution) implements IntegrationEvent {
    }

    /** {@code run} is the review round whose command this answers: an earlier one is dropped. Null from an older worker. */
    record ContextAssembled(String reviewId, long prId, String commit, String contextRef,
                            Set<String> contributingSources, Set<String> missingSources,
                            Integer run) implements IntegrationEvent {
        public ContextAssembled {
            contributingSources = contributingSources == null ? null : Set.copyOf(contributingSources);
            missingSources = missingSources == null ? null : Set.copyOf(missingSources);
        }

        public ContextAssembled(String reviewId, long prId, String commit, String contextRef,
                                Set<String> contributingSources, Set<String> missingSources) {
            this(reviewId, prId, commit, contextRef, contributingSources, missingSources, null);
        }

        /** This event as the answer to a round's command; every other component is carried over. */
        public ContextAssembled withRun(Integer answeredRun) {
            return new ContextAssembled(reviewId, prId, commit, contextRef, contributingSources, missingSources, answeredRun);
        }
    }

    /**
     * Findings ride INLINE (ADR-011); may quote source — bus at-rest posture per ADR-014. verdicts + reconcileUsage
     * are set only by the follow-up reconcile flow (ADR-019); both empty/null on a first review. {@code run} is the run
     * whose command this answers: only that run posts it. Null from an older worker, which reads as the current run. A
     * call's charge is keyed to the run on its own usage, which is an earlier one when the worker answered from its store.
     */
    record ReviewGenerated(String reviewId, long prId, String commit, ReviewResult result,
                           List<FindingVerdict> verdicts, ModelUsage reconcileUsage, Integer run)
            implements IntegrationEvent {

        public ReviewGenerated {
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
        }

        public ReviewGenerated(String reviewId, long prId, String commit, ReviewResult result) {
            this(reviewId, prId, commit, result, List.of(), null);
        }

        /** An answer that names no run. */
        public ReviewGenerated(String reviewId, long prId, String commit, ReviewResult result,
                               List<FindingVerdict> verdicts, ModelUsage reconcileUsage) {
            this(reviewId, prId, commit, result, verdicts, reconcileUsage, null);
        }

        // Withers, so a rebuild site cannot drop the run without a word.

        public ReviewGenerated withRun(Integer answeredRun) {
            return new ReviewGenerated(reviewId, prId, commit, result, verdicts, reconcileUsage, answeredRun);
        }

        public ReviewGenerated withResult(ReviewResult replacement) {
            return new ReviewGenerated(reviewId, prId, commit, replacement, verdicts, reconcileUsage, run);
        }

        public ReviewGenerated withVerdicts(List<FindingVerdict> replacement) {
            return new ReviewGenerated(reviewId, prId, commit, result, replacement, reconcileUsage, run);
        }
    }

    /**
     * The answer to a {@code VerifyFindings} (review quality increment 7c): the review's result without the findings
     * the verify call could not confirm, counted on {@code result.verifyDropped()}, and the reconcile verdicts carried
     * through. {@code verifyUsage} is the verify call's usage, null when no call was paid for; the review and
     * reconcile calls were charged on {@code ReviewGenerated}. A verify that could not run carries the result
     * unchanged, with a note on its inputs. {@code run} is the run that sent the {@code VerifyFindings}: the charge
     * is keyed to it, and only that run posts the answer.
     */
    record FindingsVerified(String reviewId, long prId, String commit, int run, ReviewResult result,
                            List<FindingVerdict> verdicts, ModelUsage verifyUsage)
            implements IntegrationEvent, ChargedReview {

        public FindingsVerified {
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
        }
    }

    /**
     * The lead {@code GenerateReview} planned separate agents (review agents, increment 2): it made the reconcile call
     * (on a re-review) and no review call. {@code separate} names the agents that run alone; {@code combined} is true
     * when the combined group has agents left in it. {@code verdicts} and {@code reconcileUsage} are the reconcile's,
     * empty and null on a first review. {@code contextRef} and {@code agents} are the lead's, so every agent command of
     * the review, a retry sent later included, recomputes the same plan. A redelivered lead emits an equal event.
     */
    record AgentsPlanned(String reviewId, long prId, String commit, int run, List<String> separate, boolean combined,
                         List<FindingVerdict> verdicts, ModelUsage reconcileUsage, String contextRef,
                         ReviewAgents agents, boolean harness) implements IntegrationEvent {

        public AgentsPlanned {
            separate = separate == null ? List.of() : List.copyOf(separate);
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
            agents = agents == null ? ReviewAgents.DEFAULT : agents;
        }

        /** A plan of API agent calls (review agents, increment 2); absent on the wire reads the same. */
        public AgentsPlanned(String reviewId, long prId, String commit, int run, List<String> separate,
                             boolean combined, List<FindingVerdict> verdicts, ModelUsage reconcileUsage,
                             String contextRef, ReviewAgents agents) {
            this(reviewId, prId, commit, run, separate, combined, verdicts, reconcileUsage, contextRef, agents, false);
        }

        /**
         * The same plan for a harness review's agent runs (increment 3), where {@code combined} means the lead run
         * exists (the combined group, the reconcile, or both); every other component carried through.
         */
        public AgentsPlanned withHarness() {
            return new AgentsPlanned(reviewId, prId, commit, run, separate, combined, verdicts, reconcileUsage,
                    contextRef, agents, true);
        }
    }

    /**
     * The answer of one {@code GenerateAgentReview}: {@code findings} counts what the worker stored under the agent's
     * claim (encrypted; the findings ride {@code FindingsMerged}, never this event). {@code agent} null is the combined
     * group. {@code failure} is null on success, else the reason the summary shows, and {@code retryable} says whether one
     * more dispatch may succeed. {@code usage} is the call's, also on a failure that was paid for, null when no call was
     * made. A harness agent run's answer (increment 3) carries no usage, since the run plane charged the run, and the
     * lead run's {@code verdicts} on a re-review; null reads as none.
     */
    record AgentReviewGenerated(String reviewId, long prId, String commit, int run, String agent, int attempt,
                                int findings, ModelUsage usage, String failure, boolean retryable,
                                List<FindingVerdict> verdicts)
            implements IntegrationEvent {

        public AgentReviewGenerated {
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
        }

        /** An API agent call's answer, with no verdicts (review agents, increment 2). */
        public AgentReviewGenerated(String reviewId, long prId, String commit, int run, String agent, int attempt,
                                    int findings, ModelUsage usage, String failure, boolean retryable) {
            this(reviewId, prId, commit, run, agent, attempt, findings, usage, failure, retryable, null);
        }

        /** The same answer with the lead run's verdicts; every other component carried through (the wither rule). */
        public AgentReviewGenerated withVerdicts(List<FindingVerdict> replacement) {
            return new AgentReviewGenerated(reviewId, prId, commit, run, agent, attempt, findings, usage, failure,
                    retryable, replacement);
        }
    }

    /**
     * The merged result of a review's separate agents (review agents, increment 2, spec §5): de-duplicated, with the 7a
     * scenario rule, the anchor-collision drop and the scope bound applied once. It goes on to the one verify call.
     * {@code answered} names the entries whose stored answers were merged ({@code ""} for the combined group); an answer
     * the worker could not read is not among them and is a failed agent on the result. Empty means nothing finished.
     */
    record FindingsMerged(String reviewId, long prId, String commit, int run, ReviewResult result,
                          List<FindingVerdict> verdicts, List<String> answered)
            implements IntegrationEvent, ChargedReview {

        public FindingsMerged {
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
            answered = answered == null ? List.of() : List.copyOf(answered);
        }
    }

    /**
     * What the worker did with a {@code LabelChecksFailed} (review waits for CI, V121): {@code LABELLED} left
     * {@code review: ci-failed} as the pull request's only {@code review: } label, {@code STALE} wrote nothing because
     * its head had moved past {@code commit}, {@code FAILED} did not label it, for {@code labelFailure}'s reason. Once
     * per skipped run ({@code round}); a redelivered command reports the recorded outcome again.
     */
    record ChecksFailedLabelled(String reviewId, String commit, int round, Outcome outcome, String labelFailure)
            implements IntegrationEvent {

        public enum Outcome { LABELLED, STALE, FAILED }
    }

<<<<<<< HEAD
    /** runToken identifies a posting failure. Older workers and other phases leave it null. */
    record ReviewFailed(String reviewId, String commit, String phase, String error, boolean retryable,
                        int attempt, boolean credentialRejected, String llmKeyId, String runToken, int dispatchRevision,
                        boolean contentCreationLimited, Integer retryAfterSeconds)
=======
    /**
     * @param credentialRejected the provider refused the credential (not a transient fault), so the orchestrator can
     *                           flag it for the operator instead of leaving a dead token inferred from repeated failures
     * @param llmKeyId           the pool id of the API key a failed {@code generate} was sent with, not a secret, so
     *                           that key is checked and not the one the round uses by now; null for any other phase and
     *                           from an older worker
     * @param runToken           the token of the run whose posting failed ({@code PostComments.runToken}); null for any
     *                           other phase and from an older worker
     * @param retryAfterSeconds  how long the forge that refused the review asked to wait; null when it did not
     * @param run                the review round whose diff or model call failed; null for a post, which has its token, and
     *                           from an older worker
     */
    record ReviewFailed(String reviewId, String commit, String phase, String error,
                        boolean retryable, int attempt, boolean credentialRejected, String llmKeyId,
                        String runToken, Integer retryAfterSeconds, Integer run)
>>>>>>> spire-base-1cff836e40eed4732f9d0020e870418c81932198
            implements IntegrationEvent {
<<<<<<< HEAD
        public ReviewFailed(String reviewId, String commit, String phase, String error, boolean retryable,
                            int attempt, boolean credentialRejected, String llmKeyId, String runToken, int dispatchRevision) {
            this(reviewId, commit, phase, error, retryable, attempt, credentialRejected, llmKeyId, runToken,
                    dispatchRevision, false, null);
=======

        /** Every failure that is not about an API key. */
        public ReviewFailed(String reviewId, String commit, String phase, String error,
                            boolean retryable, int attempt, boolean credentialRejected) {
            this(reviewId, commit, phase, error, retryable, attempt, credentialRejected, null, null, null, null);
>>>>>>> spire-base-1cff836e40eed4732f9d0020e870418c81932198
        }

        public ReviewFailed withPostingLimit(boolean content, Integer seconds) {
            return new ReviewFailed(reviewId, commit, phase, error, retryable, attempt, credentialRejected,
                    llmKeyId, runToken, dispatchRevision, content, seconds);
        }

        public ReviewFailed(String reviewId, String commit, String phase, String error, boolean retryable,
                        int attempt, boolean credentialRejected, String llmKeyId, String runToken) {
            this(reviewId, commit, phase, error, retryable, attempt, credentialRejected, llmKeyId, runToken, 0);
        }

        public ReviewFailed withDispatchRevision(int revision) {
            return new ReviewFailed(reviewId, commit, phase, error, retryable, attempt, credentialRejected,
                    llmKeyId, runToken, revision, contentCreationLimited, retryAfterSeconds);
        }

        public ReviewFailed(String reviewId, String commit, String phase, String error,
                            boolean retryable, int attempt, boolean credentialRejected, String llmKeyId) {
            this(reviewId, commit, phase, error, retryable, attempt, credentialRejected, llmKeyId, null);
        }
        public ReviewFailed(String reviewId, String commit, String phase, String error,
                            boolean retryable, int attempt, boolean credentialRejected) {
            this(reviewId, commit, phase, error, retryable, attempt, credentialRejected, null);
        }

        public ReviewFailed(String reviewId, String commit, String phase, String error,
                            boolean retryable, int attempt) {
            this(reviewId, commit, phase, error, retryable, attempt, false);
        }

        public ReviewFailed withLlmKeyId(String keyId) {
<<<<<<< HEAD
            return new ReviewFailed(reviewId, commit, phase, error, retryable, attempt, credentialRejected,
                    keyId, runToken, dispatchRevision, contentCreationLimited, retryAfterSeconds);
=======
            return new ReviewFailed(reviewId, commit, phase, error, retryable, attempt, credentialRejected, keyId,
                    runToken, retryAfterSeconds, run);
        }

        /** This failure as the answer to a round's command; every other component is carried. */
        public ReviewFailed withRun(Integer answeredRun) {
            return new ReviewFailed(reviewId, commit, phase, error, retryable, attempt, credentialRejected, llmKeyId,
                    runToken, retryAfterSeconds, answeredRun);
>>>>>>> spire-base-1cff836e40eed4732f9d0020e870418c81932198
        }

        public ReviewFailed withPosting(String token, Integer waitSeconds) {
<<<<<<< HEAD
            return new ReviewFailed(reviewId, commit, phase, error, retryable, attempt, credentialRejected,
                    llmKeyId, token, dispatchRevision, contentCreationLimited, waitSeconds);
        }

        public ReviewFailed withRunToken(String token) {
            return new ReviewFailed(reviewId, commit, phase, error, retryable, attempt, credentialRejected,
                    llmKeyId, token, dispatchRevision, contentCreationLimited, retryAfterSeconds);
        }
    }

    record PostProgress(String reviewId, String commit, String runToken, int part, int dispatchRevision,
                        java.time.Instant resumeAt, boolean contentCreationLimited) implements IntegrationEvent {
        public PostProgress(String reviewId, String commit, String runToken, int part, int dispatchRevision,
                            java.time.Instant resumeAt) {
            this(reviewId, commit, runToken, part, dispatchRevision, resumeAt, false);
=======
            return new ReviewFailed(reviewId, commit, phase, error, retryable, attempt, credentialRejected, llmKeyId,
                    token, waitSeconds, run);
>>>>>>> spire-base-1cff836e40eed4732f9d0020e870418c81932198
        }
    }

    /**
     * {@code postedVerdict}, {@code reviewRef} and {@code reviewUrl} are set only when a forge-native
     * review was posted (ADR-047): the verdict the forge holds, its review id, and the forge's own link
     * to it. Null on the legacy path and on every record from before the fields existed.
     *
     * <p>{@code labelFailure} is why the verdict label call failed (verdict labels, V120), or null when it did not run
     * or succeeded. Labelling is best effort: a failure never fails the posted review, it only raises an attention row.
     *
     * <p>{@code runToken} is the posting run's token ({@code PostComments.runToken}), so the orchestrator copies only that
     * run's outcome as the posted baseline (round-aware re-review, slice 2). Null from an older worker: the baseline is
     * then not known to be complete.
     */
    record CommentsPosted(String reviewId, long prId, String commit, String summaryThreadRef,
                          List<PostedInline> inline, List<ThreadOutcome> threadOutcomes,
                          ReviewVerdict postedVerdict, String reviewRef, String reviewUrl,
                          String labelFailure, String runToken, int dispatchRevision) implements IntegrationEvent {
        public CommentsPosted(String reviewId, long prId, String commit, String summaryThreadRef,
                          List<PostedInline> inline, List<ThreadOutcome> threadOutcomes,
                          ReviewVerdict postedVerdict, String reviewRef, String reviewUrl,
                          String labelFailure, String runToken) {
            this(reviewId, prId, commit, summaryThreadRef, inline, threadOutcomes,
                    postedVerdict, reviewRef, reviewUrl, labelFailure, runToken, 0);
        }

        public CommentsPosted withDispatchRevision(int revision) {
            return new CommentsPosted(reviewId, prId, commit, summaryThreadRef, inline, threadOutcomes,
                    postedVerdict, reviewRef, reviewUrl, labelFailure, runToken, revision);
        }


        public CommentsPosted {
            inline = inline == null ? null : List.copyOf(inline);
            threadOutcomes = threadOutcomes == null ? List.of() : List.copyOf(threadOutcomes);
        }

        /**
         * A posted inline finding, identified by the THREAD a human's reply will arrive under — which is
         * the only thing the core does with it (ownership, so the bot recognizes its own conversation).
         *
         * <p>What that id is belongs to the adapter: GitHub and Bitbucket make the comment its own thread
         * root, while GitLab posts a discussion whose id differs from the note's. The core deliberately
         * does not carry the comment id as well; modelling both here would put "some providers have two
         * ids" into shared code, and keying off the wrong one is what made a GitLab reply unrecognizable.
         */
        public record PostedInline(String threadRef, String path, int line) {
        }

        /** replyCommentId null when the reply was skipped (a human had already resolved the thread). */
        public record ThreadOutcome(String threadRef, FindingVerdict.Status status,
                                    String replyCommentId, boolean resolved) {
        }

        public CommentsPosted(String reviewId, long prId, String commit, String summaryThreadRef,
                              List<PostedInline> inline) {
            this(reviewId, prId, commit, summaryThreadRef, inline, List.of());
        }

        /** Call sites and records from before the posted-review fields existed. */
        public CommentsPosted(String reviewId, long prId, String commit, String summaryThreadRef,
                              List<PostedInline> inline, List<ThreadOutcome> threadOutcomes) {
            this(reviewId, prId, commit, summaryThreadRef, inline, threadOutcomes, null, null, null);
        }

        /** Call sites and records from before the label outcome existed (V120). */
        public CommentsPosted(String reviewId, long prId, String commit, String summaryThreadRef,
                              List<PostedInline> inline, List<ThreadOutcome> threadOutcomes,
                              ReviewVerdict postedVerdict, String reviewRef, String reviewUrl) {
            this(reviewId, prId, commit, summaryThreadRef, inline, threadOutcomes, postedVerdict, reviewRef, reviewUrl, null);
        }

        /** Call sites and records from before the run token existed (round-aware re-review, slice 2). */
        public CommentsPosted(String reviewId, long prId, String commit, String summaryThreadRef,
                              List<PostedInline> inline, List<ThreadOutcome> threadOutcomes,
                              ReviewVerdict postedVerdict, String reviewRef, String reviewUrl, String labelFailure) {
            this(reviewId, prId, commit, summaryThreadRef, inline, threadOutcomes, postedVerdict, reviewRef, reviewUrl,
                    labelFailure, null);
        }

        /** What the forge now holds, enumerated once, next to the record. */
        public CommentsPosted withPostedReview(ReviewVerdict postedVerdict, String reviewRef, String reviewUrl) {
            return new CommentsPosted(reviewId, prId, commit, summaryThreadRef, inline, threadOutcomes,
                    postedVerdict, reviewRef, reviewUrl, labelFailure, runToken, dispatchRevision);
        }

        /** Why the verdict label call failed, or null; every other component carried over. */
        public CommentsPosted withLabelFailure(String replacement) {
            return new CommentsPosted(reviewId, prId, commit, summaryThreadRef, inline, threadOutcomes,
                    postedVerdict, reviewRef, reviewUrl, replacement, runToken, dispatchRevision);
        }

        /** The token of the run that posted, from {@code PostComments.runToken}; every other component carried over. */
        public CommentsPosted withRunToken(String replacement) {
            return new CommentsPosted(reviewId, prId, commit, summaryThreadRef, inline, threadOutcomes,
                    postedVerdict, reviewRef, reviewUrl, labelFailure, replacement, dispatchRevision);
        }
    }

    /**
     * {@code usage} is the follow-up LLM call's token/cost accounting (cost breakdown, roadmap 11);
     * null when deserializing a legacy event recorded before this field existed.
     *
     * <p>{@code triggeringCommentId} is the comment this turn answers, and it is on the wire because
     * the orchestrator cannot re-derive it. The worker's idempotency claim — the thing that decides
     * whether a paid call may happen — is keyed on the (thread, triggering comment) PAIR, so turn 2 of
     * one conversation is a legitimately distinct call. A thread ref alone identifies the
     * conversation, not the turn: every turn of a thread collapsed onto one ledger identity and the
     * charges for turns 2..N were discarded as redeliveries, silently. Also null on a legacy event,
     * where the derivation falls back to the thread ref it used at the time.
     */
    record FollowUpGenerated(String reviewId, ThreadRef threadRef, String answerText,
                             ModelUsage usage, String triggeringCommentId, Decline decision)
            implements IntegrationEvent {

        /**
         * Convenience: no decision — every answer that withdrew nothing, and every event from before slice 3.
         * {@code decision} is non-null only when the answer withdrew the thread's finding ({@code DECISION: withdrawn})
         * after a reply by a person with push access; the orchestrator records it as a decline.
         */
        public FollowUpGenerated(String reviewId, ThreadRef threadRef, String answerText, ModelUsage usage,
                                 String triggeringCommentId) {
            this(reviewId, threadRef, answerText, usage, triggeringCommentId, null);
        }
    }

    /**
     * The bot's answer {@code commentId} to {@code triggeringCommentId} was posted in {@code threadRef}, so that
     * reply's "responding" mark ends (V122); an event from before that component names none and ends every mark.
     *
     * <p>{@code countsTurn} is true on every event a worker emits since the turn receipts (V110) exist, and the
     * orchestrator then counts the answer as a turn once, whatever replays follow. It is absent, so false, on an event
     * from before them: nothing durable says whether it was counted, and its replay can come back in any order, so the
     * orchestrator files it and counts nothing (review of PR #371, code-quality/M-1). No shorter constructor: a site
     * that forgets the flag must not compile into an uncounted answer.
     */
    record FollowUpPosted(String reviewId, ThreadRef threadRef, String commentId, boolean countsTurn,
                          String triggeringCommentId) implements IntegrationEvent {
    }

    /** The worker stayed quiet on a reply in {@code threadRef}: see {@link FollowUpDeclineReason}. */
    record FollowUpDeclined(String reviewId, ThreadRef threadRef, String triggeringCommentId,
                            FollowUpDeclineReason reason) implements IntegrationEvent {
    }

    /**
     * The turn-cap hand-off notice was posted in {@code threadRef} (the conversation root) as
     * {@code commentId}.
     *
     * <p>Deliberately NOT a {@link FollowUpPosted}: that event bumps the thread's turn count, so
     * reusing it would let the notice about running out of turns consume one.
     */
    record TurnCapNotified(String reviewId, ThreadRef threadRef, String commentId) implements IntegrationEvent {
    }

    /**
     * The archived notice was posted. Deliberately NOT FollowUpPosted, which bumps the conversation
     * turn count — this notice consumes no turn and involves no model. {@code threadRef} is null when
     * the notice went to the top-level PR comment.
     */
    record ArchivedNotified(String reviewId, ThreadRef threadRef, String commentId)
            implements IntegrationEvent {
    }

    /**
     * The in-thread confirmation that a {@code /finding} was filed was posted, at {@code commentId}
     * in the conversation ROOT {@code threadRef}.
     *
     * <p>Deliberately NOT {@link FollowUpPosted}: filing a finding is not the bot taking a turn in the
     * conversation, so this must not bump the thread's turn count, exactly as {@link TurnCapNotified}
     * does not. Without a result event here nothing links the posted comment back to the conversation
     * root, so a reply to it — on an SCM that threads by immediate parent — would resolve to a fresh
     * root instead of being recognized as this conversation (the defect class {@code root_ref}, V24,
     * exists to fix).
     */
    record FindingConfirmed(String reviewId, ThreadRef threadRef, String commentId)
            implements IntegrationEvent {
    }

    /**
     * The in-thread reply that a {@code /finding} could not be filed was posted, at {@code commentId}
     * in the conversation ROOT {@code threadRef}. Only ever emitted when there was somewhere to
     * reply — see {@code RefuseFinding}.
     *
     * <p>Deliberately NOT {@link FollowUpPosted}, for the same reason {@link FindingConfirmed} is not:
     * a refusal is not a conversational turn, and the link back to the root is what makes a human's
     * reply to it recognized as part of the same conversation.
     */
    record FindingRefused(String reviewId, ThreadRef threadRef, String commentId)
            implements IntegrationEvent {
    }

    /**
     * The worker prepared a harness review's input files (harness reviews, step 6). It always carries its inputs,
     * {@code NONE} when there are none, and prints their sizes, never their text. {@code deltaFrom} (round-aware
     * re-review, slice 2) is the last reviewed head when the forge confirmed it is an ancestor of this head and the
     * change since it touches the pull request's files; null is the whole change. The orchestrator uses it only from
     * round 2.
     */
    record HarnessReviewPrepared(String reviewId, long prId, String commit, int round, ReviewRunBinding.Kind kind,
                                 HarnessReviewInputs inputs, HarnessAgentEntry entry, String deltaFrom)
            implements IntegrationEvent {
        public HarnessReviewPrepared {
            java.util.Objects.requireNonNull(inputs, "A prepared harness review carries its inputs");
        }

        /** Today's single run: no agent entry. */
        public HarnessReviewPrepared(String reviewId, long prId, String commit, int round, ReviewRunBinding.Kind kind,
                                     HarnessReviewInputs inputs) {
            this(reviewId, prId, commit, round, kind, inputs, null, null);
        }

        /** Without a delta: the whole change. */
        public HarnessReviewPrepared(String reviewId, long prId, String commit, int round, ReviewRunBinding.Kind kind,
                                     HarnessReviewInputs inputs, HarnessAgentEntry entry) {
            this(reviewId, prId, commit, round, kind, inputs, entry, null);
        }

        /**
         * The same inputs for one agent entry (review agents, increment 3), its {@code paths} filled; every other
         * component carried through (the wither rule).
         */
        public HarnessReviewPrepared withEntry(HarnessAgentEntry replacement) {
            return new HarnessReviewPrepared(reviewId, prId, commit, round, kind, inputs, replacement, deltaFrom);
        }

        /** The same event with the head the agent diffs from; every other component carried through. */
        public HarnessReviewPrepared withDeltaFrom(String replacement) {
            return new HarnessReviewPrepared(reviewId, prId, commit, round, kind, inputs, entry, replacement);
        }
    }

    /**
     * The worker prepared a reply on a harness (harness reviews, step 7): {@code commit} is the pull request's head it
     * read, which the run checks out, and {@code inputs} hold {@code thread.md}. It prints sizes, never text.
     */
    record HarnessReplyPrepared(String reviewId, long prId, String commit, ThreadRef threadRef,
                                String triggeringCommentId, int round, HarnessReviewInputs inputs)
            implements IntegrationEvent {
        public HarnessReplyPrepared {
            java.util.Objects.requireNonNull(inputs, "A prepared harness reply carries its inputs");
        }
    }

    /**
     * The worker finished a harness review's answer into findings and verdicts (harness reviews, step 6). Null
     * {@code verdicts} read as none. It prints counts, never a finding's text.
     */
    record HarnessReviewGenerated(String reviewId, long prId, String commit, int round, ReviewResult result,
                                  List<FindingVerdict> verdicts) implements IntegrationEvent {

        public HarnessReviewGenerated {
            verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
        }

        /** The API path's event, applied the same way. No {@code reconcileUsage}: {@code ReviewRunCharges} charged the run. */
        public ReviewGenerated toReviewGenerated() {
            return new ReviewGenerated(reviewId, prId, commit, result, verdicts, null, round);
        }

        @Override
        public String toString() {
            int findings = result == null || result.findings() == null ? 0 : result.findings().size();
            return "HarnessReviewGenerated[reviewId=" + reviewId + ", prId=" + prId + ", commit=" + commit
                    + ", round=" + round + ", findings=" + findings + ", verdicts=" + verdicts.size() + "]";
        }
    }

    /**
     * The worker could not prepare or finish a harness review (harness reviews, step 6). It names the round it worked
     * for, as {@link HarnessReviewGenerated} does: a forced re-run keeps the commit, so only the round tells a late
     * failure of round 1 from one of round 2 (review of PR #370, code-quality/H-1). Its fields mirror
     * {@link ReviewFailed}'s rather than nesting one, so the contract snapshot sees every component.
     */
    record HarnessReviewFailed(String reviewId, String commit, int round, String phase, String error,
                               boolean retryable, boolean credentialRejected, HarnessAgentEntry entry)
            implements IntegrationEvent {

        /** Today's single run: no agent entry. */
        public HarnessReviewFailed(String reviewId, String commit, int round, String phase, String error,
                                   boolean retryable, boolean credentialRejected) {
            this(reviewId, commit, round, phase, error, retryable, credentialRejected, null);
        }

        /**
         * The same failure of one agent entry (review agents, increment 3); every other component carried through
         * (the wither rule).
         */
        public HarnessReviewFailed withEntry(HarnessAgentEntry replacement) {
            return new HarnessReviewFailed(reviewId, commit, round, phase, error, retryable, credentialRejected,
                    replacement);
        }

        /** The API path's failure, applied the same way once the round is known to be current; attempt 1. */
        public ReviewFailed toReviewFailed() {
            return new ReviewFailed(reviewId, commit, phase, error, retryable, 1, credentialRejected);
        }
    }
}
