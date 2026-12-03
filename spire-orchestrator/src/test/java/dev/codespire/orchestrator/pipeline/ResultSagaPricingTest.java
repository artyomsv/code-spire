package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.IntegrationEvent.ContextAssembled;
import dev.codespire.contract.event.IntegrationEvent.FollowUpGenerated;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.prompt.WorkerPromptTemplates;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two behaviours, at the two points where a pricing decision is still possible.
 *
 * <p>Before the spend: an unpriceable model must not produce a GenerateReview at all. After it:
 * whatever the call cost must be recorded as charge lines keyed so redelivery is a no-op.
 *
 * <p>Collaborators are field-injected fakes, same posture as {@link ResultSagaRetryTest} — no CDI
 * container, no mocking framework.
 */
class ResultSagaPricingTest {

    private static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#1";
    private static final String COMMIT = "TESTSHA00000";

    private final List<ActionCommand> emitted = new ArrayList<>();
    private final FakeProjection projection = new FakeProjection();

    /** Which run the fake {@link ReviewRuns} reports; a test bumps it to stand for a re-run. */
    private int run = ReviewRuns.FIRST_RUN;

    /**
     * A {@link dev.codespire.orchestrator.memory.PreferenceFilter} that hides nothing.
     *
     * <p>Overridden rather than injected for the same reason as the projection above: the real one
     * reads learned_preference through a datasource these unit tests do not have.
     */
    private static final dev.codespire.orchestrator.memory.PreferenceFilter NO_PREFERENCES =
            new dev.codespire.orchestrator.memory.PreferenceFilter() {
                @Override
                public Filtered apply(dev.codespire.contract.scm.RepoRef repo,
                        dev.codespire.contract.review.ReviewResult result) {
                    return new Filtered(result, java.util.List.of());
                }
            };

    /**
     * A {@link dev.codespire.orchestrator.readmodel.FindingProjection} that writes nothing.
     *
     * <p>Every method is overridden deliberately. These are plain unit tests with no datasource, so
     * an un-overridden one would open a real connection -- the exact trap recorded when making
     * {@code setNote} always write turned a saga fake into a live database call.
     */
    private static final dev.codespire.orchestrator.readmodel.FindingProjection SILENT_FINDINGS =
            new dev.codespire.orchestrator.readmodel.FindingProjection() {
                @Override
                public void recordGenerated(String reviewId, int round, String commit,
                        java.util.List<dev.codespire.contract.review.Finding> findings) {
                }

                @Override
                public void recordThreadRefs(String reviewId,
                        java.util.List<dev.codespire.contract.event.IntegrationEvent.CommentsPosted.PostedInline> posted) {
                }

                @Override
                public void recordVerdicts(String reviewId, int round,
                        java.util.List<dev.codespire.contract.review.FindingVerdict> verdicts) {
                }

                @Override
                public void markSuppressed(String reviewId, int round,
                        dev.codespire.orchestrator.readmodel.SuppressionBatch batch) {
                }
            };

    @Test
    void contextAssembledDoesNotGenerateAReviewWhenTheModelCannotBePriced() {
        ResultSaga saga = sagaFor("TEST-UNPRICEABLE", false);

        saga.on(contextAssembled(REVIEW_ID, COMMIT));

        assertTrue(emitted.isEmpty(), "no paid command may be emitted for an unpriceable model");
        assertTrue(projection.note().contains("pricing"),
                "the dashboard must say WHY nothing ran, not leave a silent stall");
    }

    @Test
    void contextAssembledGeneratesAReviewWhenTheModelIsPriceable() {
        ResultSaga saga = sagaFor("TEST-PRICEABLE", true);

        saga.on(contextAssembled(REVIEW_ID, COMMIT));

        assertEquals(1, emitted.size());
        assertInstanceOf(ActionCommand.GenerateReview.class, emitted.get(0));
    }

    /**
     * The review spends the credential resolved for ITS repository, not the global default.
     *
     * <p>{@code resolveDefault} answers too, with a different value, so a saga that still asks for the
     * default fails this assertion instead of opening a database from a unit test.
     */
    @Test
    void contextAssembledSpendsTheCredentialResolvedForThisReview() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId) {
                return DefaultLlm.spendable("TEST-REPOSITORY-CRED-" + reviewId, "TEST-MODEL");
            }

            @Override
            public DefaultLlm resolveDefault(String workspace) {
                return DefaultLlm.spendable("TEST-DEFAULT-CRED", "TEST-MODEL");
            }
        };

        saga.on(contextAssembled(REVIEW_ID, COMMIT));

        assertEquals(1, emitted.size());
        ActionCommand.GenerateReview command =
                assertInstanceOf(ActionCommand.GenerateReview.class, emitted.get(0));
        assertEquals("TEST-REPOSITORY-CRED-" + REVIEW_ID, command.llmCredential(),
                "the review must carry the credential resolved for its own repository");
    }

    /** A repository whose named provider is switched off refuses; the default is never spent instead. */
    @Test
    void contextAssembledRefusesWhenTheRepositoryProviderIsSwitchedOff() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId) {
                return DefaultLlm.repositoryProviderOff("TEST-PROVIDER-OFF");
            }

            @Override
            public DefaultLlm resolveDefault(String workspace) {
                return DefaultLlm.spendable("TEST-DEFAULT-CRED", "TEST-MODEL");
            }
        };

        saga.on(contextAssembled(REVIEW_ID, COMMIT));

        assertTrue(emitted.isEmpty(), "a switched-off provider must not fall back to the default");
        assertTrue(projection.note().contains("TEST-PROVIDER-OFF"),
                "the dashboard must name the provider that is switched off: " + projection.note());
    }

    /**
     * The prompt {@link WorkerPromptTemplates} resolves must be the one that actually reaches the
     * command — not merely resolved and discarded. {@code GenerateReview} has 9-/10-arg convenience
     * constructors that silently default {@code reviewPrompt}/{@code reconcilePrompt} to null (see
     * {@code ActionCommand.java}), so a future refactor that switched to either would compile cleanly
     * and disable every repo-scoped prompt customization with nothing failing; every other test in
     * this class stubs {@code promptTemplates} to always return null, which cannot tell that apart
     * from the value never being wired at all.
     */
    @Test
    void contextAssembledCarriesTheResolvedPromptOntoGenerateReview() {
        ResultSaga saga = sagaFor("TEST-PRICEABLE", true);
        // Only answers for the exact (kind, repo) this review's command is expected to carry — a
        // stub that answered for every repo could not tell "the right value was passed through"
        // from "some value was passed through".
        saga.promptTemplates = new WorkerPromptTemplates() {
            @Override
            public dev.codespire.contract.llm.PromptTemplate forKind(
                    dev.codespire.contract.llm.PromptKind kind, dev.codespire.contract.scm.RepoRef repo) {
                if (!repo.equals(new dev.codespire.contract.scm.RepoRef("TEST-WS", "TEST-REPO"))) {
                    return null;
                }
                return switch (kind) {
                    case REVIEW -> new dev.codespire.contract.llm.PromptTemplate(
                            kind, "TEST-CANARY-REVIEW-PERSONA", "TEST-CANARY-BODY {{diff}}");
                    case RECONCILE -> new dev.codespire.contract.llm.PromptTemplate(
                            kind, "TEST-CANARY-RECONCILE-PERSONA", "TEST-CANARY-BODY {{diff}}");
                    case LENS_RULES -> new dev.codespire.contract.llm.PromptTemplate(kind, "- TEST-CANARY-RULE", "");
                    default -> null;
                };
            }
        };

        saga.on(contextAssembled(REVIEW_ID, COMMIT));

        assertEquals(1, emitted.size());
        ActionCommand.GenerateReview command =
                assertInstanceOf(ActionCommand.GenerateReview.class, emitted.get(0));
        assertEquals("TEST-CANARY-REVIEW-PERSONA", command.reviewPrompt().system(),
                "the review prompt WorkerPromptTemplates resolved must be the one the command carries");
        assertEquals("TEST-CANARY-RECONCILE-PERSONA", command.reconcilePrompt().system(),
                "the reconcile prompt WorkerPromptTemplates resolved must be the one the command carries");
        assertEquals(new dev.codespire.contract.llm.LensAdditions("", "", "- TEST-CANARY-RULE", ""),
                command.lensAdditions(), "the repository's lens additions must be the ones the command carries");
    }

    /** No additions anywhere keep the command as it was: null, so an older worker sees nothing new. */
    @Test
    void noLensAdditionsTravelAsNull() {
        ResultSaga saga = sagaFor("TEST-PRICEABLE", true);

        saga.on(contextAssembled(REVIEW_ID, COMMIT));

        ActionCommand.GenerateReview command =
                assertInstanceOf(ActionCommand.GenerateReview.class, emitted.get(0));
        assertNull(command.lensAdditions());
    }

    @Test
    void reviewGeneratedRecordsChargeLinesUnderADeterministicCallRef() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);

        saga.on(reviewGenerated(REVIEW_ID, COMMIT, ModelUsage.of("TEST-MODEL", 1_000_000, 500_000)));

        assertEquals(1, projection.recordedCalls().size());
        assertEquals("review::TEST-WS/TEST-REPO#1|TESTSHA00000|REVIEW",
                projection.recordedCalls().get(0).callRef());
    }

    /**
     * A review result with no token usage must not take the whole handler down.
     *
     * <p>{@code charge} dereferences the usage for the model name, and this was the one of three call
     * sites with no null check — so a usage-less result dead-lettered the result event, losing the
     * findings, the reconciliation and the PostComments command along with the charge. Nothing is
     * charged (there is no model to name, and {@code llm_charge.model} is NOT NULL), but everything
     * else on the path still runs.
     */
    @Test
    void aReviewResultWithNoUsageStillCompletesWithoutCharging() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);

        saga.on(reviewGenerated(REVIEW_ID, COMMIT, null));

        assertTrue(projection.recordedCalls().isEmpty(), "there is no model to charge this under");
        assertEquals(1, emitted.size(), "the rest of the path must still run — this is not a failure");
        assertInstanceOf(ActionCommand.PostComments.class, emitted.get(0));
    }

    /**
     * A re-run's call is charged under its own ref, on the very same commit.
     *
     * <p>The Re-run button clears the worker's cached result so the LLM genuinely runs again, which
     * makes the commit alone the wrong identity: run 2 resolved to run 1's {@code call_ref} and
     * {@code recordCharges}' {@code ON CONFLICT DO NOTHING} dropped the whole call. As with the
     * conversation-turn defect above, the fake projection records what it is handed, so the flaw shows
     * here as two calls sharing one ref and in production as a missing row.
     */
    @Test
    void aSecondRunOnTheSameCommitIsChargedUnderItsOwnRef() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);
        ModelUsage usage = ModelUsage.of("TEST-MODEL", 1_000_000, 500_000);

        saga.on(reviewGenerated(REVIEW_ID, COMMIT, usage));
        run = 2; // the operator pressed Re-run: same commit, cached result dropped, LLM runs again
        saga.on(reviewGenerated(REVIEW_ID, COMMIT, usage));

        assertEquals(List.of("review::TEST-WS/TEST-REPO#1|TESTSHA00000|REVIEW",
                        "review::TEST-WS/TEST-REPO#1|TESTSHA00000#run2|REVIEW"),
                projection.recordedCalls().stream().map(ChargeCall::callRef).toList(),
                "run 1 keeps the bare commit; run 2 must not reuse it");
    }

    /**
     * The other side of the same property, and the one that must NOT change: an ADR-016 auto-retry
     * re-dispatches a call that was already paid for.
     *
     * <p>{@code onReviewFailed} deliberately leaves the worker's idempotency claims in place, so the
     * worker re-emits its PERSISTED result — one paid call, delivered twice, within one run. The run
     * number does not move (no new {@code ReviewRequested} is recorded), so the charges collapse. Asserted
     * beside the re-run case above because the two need opposite treatment: without both halves, "give a
     * re-run a new identity" could be satisfied by a per-delivery identity that charges every retry
     * again — turning silently lost charges into silently inflated ones, which is worse for the spend cap
     * this ledger exists to enable.
     */
    @Test
    void anAutoRetryRedeliveringOnePaidCallKeepsOneChargeIdentity() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);
        ModelUsage usage = ModelUsage.of("TEST-MODEL", 1_000_000, 500_000);

        saga.on(reviewGenerated(REVIEW_ID, COMMIT, usage));
        saga.on(reviewGenerated(REVIEW_ID, COMMIT, usage));

        assertEquals(1, projection.recordedCalls().stream().map(ChargeCall::callRef).distinct().count(),
                "a re-emitted persisted result is the same paid call and must charge once");
    }

    /**
     * A superseded run's paid call still enters the ledger, even though nothing else about it does.
     *
     * <p>The money was spent before this event existed: the worker's PR-head re-check runs BEFORE the
     * call, so a commit pushed while the call is in flight cannot un-spend it. Dropping the whole
     * handler therefore discarded a real charge — which stopped being an under-reported cost card the
     * moment the ledger became an enforcement input, since push-then-push in a loop then buys uncounted
     * paid calls without bound.
     *
     * <p>The second assertion is the half that keeps this from being a licence to act on a stale run:
     * everything downstream of the charge must still be dropped.
     */
    @Test
    void aSupersededRunsPaidCallIsStillCharged() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);

        saga.on(reviewGenerated(REVIEW_ID, "TESTSHA-SUPERSEDED",
                ModelUsage.of("TEST-MODEL", 1_000_000, 500_000)));

        assertEquals(1, projection.recordedCalls().size(),
                "a superseded run's charge is real spend and must be counted, or the cap is evadable "
                        + "by pushing again mid-call");
        assertTrue(emitted.isEmpty(),
                "and the stale run must still not drive the pipeline forward");
    }

    /** The reconcile call is its own charge, under its own ref, so it cannot collide with the review. */
    @Test
    void aReconcileCallIsChargedSeparatelyFromTheReviewCall() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);
        ModelUsage reviewUsage = ModelUsage.of("TEST-MODEL", 800_000, 400_000);
        ModelUsage reconcileUsage = ModelUsage.of("TEST-MODEL", 200_000, 100_000);
        ReviewResult result = new ReviewResult(List.of(), "reconciled", reviewUsage);

        saga.on(new ReviewGenerated(REVIEW_ID, 1L, COMMIT, result, List.of(), reconcileUsage));

        assertEquals(2, projection.recordedCalls().size());
        assertTrue(projection.recordedCalls().stream()
                .anyMatch(c -> c.callRef().endsWith("|RECONCILE")));
    }

    /**
     * A follow-up is keyed to its thread AND the comment it answers — the pair the worker claims
     * under, not just the thread half of it.
     */
    @Test
    void aFollowUpIsChargedUnderItsThreadAndTriggeringComment() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);
        ModelUsage usage = ModelUsage.of("TEST-MODEL", 300_000, 150_000);

        saga.on(followUp("TEST-THREAD-1", "TEST-COMMENT-1", usage));

        assertEquals("review::TEST-WS/TEST-REPO#1|TEST-THREAD-1:TEST-COMMENT-1|FOLLOWUP",
                projection.recordedCalls().get(0).callRef());
    }

    /**
     * Harness reviews, step 7: a harness reply's FollowUpGenerated carries no usage, because ReviewRunCharges charged the
     * run under this same identity. The API reply in the same fixture, with usage, is the control.
     */
    @Test
    void aHarnessFollowUpGeneratedIsNeverCharged() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);

        saga.on(followUp("TEST-THREAD-7", "TEST-COMMENT-7", null));
        assertEquals(0, projection.recordedCalls().size(), "the run was charged once, by ReviewRunCharges");

        saga.on(followUp("TEST-THREAD-7", "TEST-COMMENT-8", ModelUsage.of("TEST-MODEL", 300_000, 150_000)));
        assertEquals(1, projection.recordedCalls().size(), "the control: an API reply is charged here");
    }

    /**
     * Every turn of one conversation is its own paid call, so every turn needs its own ledger identity.
     *
     * <p>The worker claims per (thread, triggering comment) and permits turn 2 to spend; the
     * orchestrator derived its {@code call_ref} from the thread alone, so turns 2..N resolved to turn
     * 1's ref and {@code recordCharges}' {@code ON CONFLICT DO NOTHING} dropped them — no row, no log,
     * no attention row. With a default turn cap of 4 (and no cap at all once the bot is @-mentioned)
     * that is most of a conversation's spend missing from the total an operator reads.
     *
     * <p>The DISTINCT count is the assertion that matters: the fake projection records every call it
     * is handed, where the real {@code recordCharges} drops a colliding one at the database. So the
     * defect shows here as two calls sharing one ref, and in production as a missing row.
     */
    @Test
    void twoTurnsOfOneConversationAreTwoDistinctCharges() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);

        saga.on(followUp("TEST-THREAD-2", "TEST-COMMENT-1", ModelUsage.of("TEST-MODEL", 300_000, 150_000)));
        saga.on(followUp("TEST-THREAD-2", "TEST-COMMENT-2", ModelUsage.of("TEST-MODEL", 400_000, 200_000)));

        assertEquals(2, projection.recordedCalls().stream().map(ChargeCall::callRef).distinct().count(),
                "two turns sharing one call_ref means the second is discarded as a redelivery");
        assertEquals(2, projection.recordedCalls().size(),
                "each turn is a separate paid call and must be charged separately");
    }

    /**
     * The same turn delivered twice must still collapse — that is what the derived ref is FOR. Without
     * this, "make the ref unique per turn" could be satisfied by making it unique per delivery, which
     * would double-charge on every redelivery.
     */
    @Test
    void theSameTurnRedeliveredKeepsOneChargeIdentity() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);
        ModelUsage usage = ModelUsage.of("TEST-MODEL", 300_000, 150_000);

        saga.on(followUp("TEST-THREAD-3", "TEST-COMMENT-9", usage));
        saga.on(followUp("TEST-THREAD-3", "TEST-COMMENT-9", usage));

        assertEquals(1, projection.recordedCalls().stream().map(ChargeCall::callRef).distinct().count(),
                "a redelivered turn is the same call and must resolve to the same ref");
    }

    /**
     * A legacy event — recorded before {@code triggeringCommentId} existed — must still charge rather
     * than fail. It falls back to the thread ref, which is the identity it was written under, so a
     * replay reproduces its original {@code call_ref} instead of a new one.
     */
    @Test
    void aLegacyFollowUpWithoutATriggeringCommentFallsBackToItsThreadRef() {
        ResultSaga saga = sagaFor("TEST-MODEL", true);

        saga.on(followUp("TEST-THREAD-4", null, ModelUsage.of("TEST-MODEL", 300_000, 150_000)));

        assertEquals("review::TEST-WS/TEST-REPO#1|TEST-THREAD-4|FOLLOWUP",
                projection.recordedCalls().get(0).callRef());
    }

    // ---- wiring --------------------------------------------------------------

    /** A saga wired for the ContextAssembled/ReviewGenerated/FollowUpGenerated paths, with the
     *  registry's priceability fixed to {@code priceable} and its default model to {@code model}. */
    private ResultSaga sagaFor(String model, boolean priceable) {
        ResultSaga saga = new ResultSaga();
        saga.findings = SILENT_FINDINGS;
        saga.preferenceFilter = NO_PREFERENCES;
        saga.lifecycle = new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                return List.of();
            }

            @Override
            public ReviewState currentState(String reviewId) {
                return new ReviewState(reviewId, null, 1L, ReviewState.Status.REVIEWING,
                        COMMIT, Set.of(), null, java.util.Map.of(), Set.of());
            }
        };
        saga.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
            }
        };
        saga.commands = new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                emitted.add(command);
            }
        };
        saga.projection = projection;
        saga.workerCredentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("packed-scm-cred");
            }
        };
        // Priceability now arrives WITH the credential, so this one fake decides both — a caller can no
        // longer resolve a credential without being told whether spending it can be priced.
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId) {
                return priceable ? DefaultLlm.spendable("packed-llm-cred", model)
                        : DefaultLlm.notPriceable(model);
            }
        };
        saga.llmModels = new LlmModelRegistry() {
            @Override
            public List<ChargeLine> priceCall(String candidate, ModelUsage usage) {
                return List.of(ChargeLine.metered(dev.codespire.contract.review.TokenType.TOTAL,
                        usage.reportedTotal(), 1L));
            }
        };
        saga.promptTemplates = new WorkerPromptTemplates() {
            @Override
            public dev.codespire.contract.llm.PromptTemplate forKind(
                    dev.codespire.contract.llm.PromptKind kind, dev.codespire.contract.scm.RepoRef repo) {
                return null;
            }
        };
        saga.runs = new ReviewRuns() {
            @Override
            public int currentRun(String reviewId) {
                return run;
            }

            // Overridden too, and not by accident: the real one opens a connection, so leaving it
            // alone turns this fake into a live database call -- the trap already recorded for
            // setNote and recordCharges.
            @Override
            public int roundOrUnknown(String reviewId) {
                return run;
            }
        };
        // Task 6's pre-spend gate runs on every ContextAssembled; uncapped here since this suite's own
        // assertions are about pricing and charge identity, not the cap — see SpendCapGateTest for the
        // gate itself.
        saga.spendGate = new dev.codespire.orchestrator.caps.SpendGate() {
            @Override
            public Decision decide() {
                return Decision.of(dev.codespire.orchestrator.caps.CapRefusal.allow());
            }
        };
        // Harness reviews, step 5: every ContextAssembled asks whether the repository reviews on a harness. This
        // suite's repositories review on the API; the real one reads the registry and the review row from a database.
        saga.harnessStart = new dev.codespire.orchestrator.review.run.HarnessReviewStart() {
            @Override
            public Decision start(ContextAssembled event) {
                return new NotHarness();
            }
        };
        return saga;
    }

    private static ContextAssembled contextAssembled(String reviewId, String commit) {
        return new ContextAssembled(reviewId, 1L, commit, "context-ref", Set.of(), Set.of());
    }

    private static ReviewGenerated reviewGenerated(String reviewId, String commit, ModelUsage usage) {
        ReviewResult result = new ReviewResult(List.of(), "summary", usage);
        return new ReviewGenerated(reviewId, 1L, commit, result);
    }

    private static FollowUpGenerated followUp(String threadRef, String triggeringCommentId, ModelUsage usage) {
        return new FollowUpGenerated(REVIEW_ID, new ThreadRef(threadRef), "because it leaks a resource",
                usage, triggeringCommentId);
    }

    /**
     * A hand-rolled {@link ReviewProjection} fake, extended (per the pattern in
     * {@link ResultSagaRetryTest}) with a {@code note()} accessor and a {@code recordCharges} capture
     * — the concrete real method would otherwise run its real, DataSource-backed body against an
     * instance that was never given one.
     */
    private static final class FakeProjection extends ReviewProjection {
        private String note = "";
        private final List<ChargeCall> recordedCalls = new ArrayList<>();

        // The verdict decision (ADR-047) reads these on every ReviewGenerated; the real ones open a
        // connection this fake never got — the same trap recorded for setNote and recordCharges.
        @Override
        public Optional<java.util.UUID> repositoryIdOf(String reviewId) {
            return Optional.empty();
        }

        @Override
        public int openBlocking(String reviewId, dev.codespire.orchestrator.repository.BlockApprovalAt level) {
            return 0;
        }

        String note() {
            return note;
        }

        List<ChargeCall> recordedCalls() {
            return recordedCalls;
        }

        @Override
        public void appendEvent(String reviewId, String lane, String type, String detail) {
        }

        @Override
        public void appendEvent(dev.codespire.orchestrator.readmodel.EventLine line) {
        }

        @Override
        public void updateStage(String reviewId, int stage) {
        }

        @Override
        public void setNote(String reviewId, String note) {
            this.note = note;
        }

        // Cleared on every ContextAssembled before the harness decision (step 5); the real one opens a database.
        @Override
        public void setHarnessRefusal(String reviewId, String reason) {
        }

        @Override
        public Optional<PriorRun> priorRunFor(String reviewId) {
            return Optional.empty();
        }

        // Read on every ReviewGenerated for PostComments.runToken; the real one opens a database.
        @Override
        public Optional<String> runTokenOf(String reviewId) {
            return Optional.empty();
        }

        @Override
        public void recordOutcome(String reviewId, ReviewResult result, int stage) {
        }

        @Override
        public void recordReconciliation(String reviewId, List<FindingVerdict> verdicts,
                List<PriorFinding> priorFindings) {
        }

        @Override
        public void recordOpenFindings(String reviewId, ReviewResult result, List<FindingVerdict> verdicts,
                List<PriorFinding> priorFindings) {
        }

        @Override
        public void touch(String reviewId) {
        }

        @Override
        public void recordCharges(ChargeCall call) {
            recordedCalls.add(call);
        }
    }
}
