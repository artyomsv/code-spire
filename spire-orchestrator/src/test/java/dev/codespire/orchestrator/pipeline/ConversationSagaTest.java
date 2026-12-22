package dev.codespire.orchestrator.pipeline;

import io.quarkus.test.security.TestSecurity;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.AuthorReplied;
import dev.codespire.contract.review.ConversationLevel;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadLocation;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.provider.ConversationLevels;
import dev.codespire.orchestrator.provider.ReviewProviderResolver;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.prompt.WorkerPromptTemplates;
import dev.codespire.orchestrator.readmodel.EventLine;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Pure-logic coverage for the scope-B (@-mention) and allowlist gates, plus the topLevel
 * (summary-thread) routing in {@link ConversationSaga#planFollowUp}. Collaborators are
 * field-injected, so hand-written fakes are set directly — no CDI container, no mocking
 * framework (mirrors {@link IntegrationSagaPolicyTest}). Full choreography beyond routing is
 * covered by the deferred @QuarkusTest E2E. */
class ConversationSagaTest {

    // The mention SYNTAX is each ingress's business now (its own tests cover extraction). What the
    // saga must get right is the comparison: this is a membership test over already-parsed
    // identities, so no provider's rendering appears here.

    @Test
    void aMentionedUsernameMatchesRegardlessOfCase() {
        assertTrue(ConversationSaga.mentionsBot(List.of("code-spire"), "code-spire", null));
        assertTrue(ConversationSaga.mentionsBot(List.of("Code-Spire"), "code-spire", null));
        assertTrue(ConversationSaga.mentionsBot(List.of("someone", "code-spire"), "code-spire", null),
                "the bot counts as mentioned even when it is not the only one");
        assertFalse(ConversationSaga.mentionsBot(List.of("code-spireworks"), "code-spire", null),
                "a longer name that merely starts with the bot's is a different account");
    }

    @Test
    void anAccountIdMustMatchExactlyBecauseItIsAnOpaqueKey() {
        String botId = "TEST-account-0001";
        assertTrue(ConversationSaga.mentionsBot(List.of(botId), null, botId));
        assertTrue(ConversationSaga.mentionsBot(List.of(botId), "code-spire-bot", botId));
        assertFalse(ConversationSaga.mentionsBot(List.of("TEST-account-0002"), "code-spire-bot", botId));
    }

    @Test
    void noMentionsOrAnUnresolvedBotIdentityNeverMatches() {
        assertFalse(ConversationSaga.mentionsBot(List.of(), "code-spire", null));
        assertFalse(ConversationSaga.mentionsBot(null, "code-spire", null));
        // A blank identity must not turn every mention into a hit.
        assertFalse(ConversationSaga.mentionsBot(List.of("someone"), "", null));
        assertFalse(ConversationSaga.mentionsBot(List.of("someone"), null, null));
        assertFalse(ConversationSaga.mentionsBot(List.of("TEST-account-0001"), "code-spire-bot", ""));
    }

    @Test
    void emptyAllowlistAllowsEveryone() {
        assertTrue(ConversationSaga.allowlistAllows(List.of(), Author.of("42", "octocat", "Octo Cat")));
        assertTrue(ConversationSaga.allowlistAllows(null, Author.of("42", "octocat", "Octo Cat")));
    }

    @Test
    void nonEmptyAllowlistMatchesByIdOrUsername() {
        assertTrue(ConversationSaga.allowlistAllows(List.of("octocat"), Author.of("42", "octocat", "Octo Cat")));
        assertTrue(ConversationSaga.allowlistAllows(List.of("42"), Author.of("42", "octocat", "Octo Cat")));
        assertFalse(ConversationSaga.allowlistAllows(List.of("someone-else"), Author.of("42", "octocat", "Octo Cat")));
        assertFalse(ConversationSaga.allowlistAllows(List.of("octocat"), null));
    }

    // --- topLevel (summary-thread) routing ---

    private static AuthorReplied topLevelReply(String reviewId) {
        return new AuthorReplied(new RepoRef("acme", "web"), 412L, reviewId,
                new ThreadRef("555"), "555", "looks wrong to me",
                Author.of("human-1", "alice", "Alice"), true);
    }

    private static ScmProvider githubProvider() {
        return new ScmProvider(UUID.randomUUID(), "GH", "github", "https://x",
                "bearer", null, "secret", "acct", true, List.of(), "code-spire", "EXPLAIN",
                ProviderRole.REVIEWER);
    }

    /**
     * A projection whose posted-run snapshot holds {@code findings} and whose summary is "sum-1".
     * The saga reads the snapshot to build the reply prompt's "belongs to another thread" list, so
     * every answer-path test needs one — a real {@link ReviewProjection} would hit the database.
     */
    private static ReviewProjection projectionWith(List<PriorFinding> findings) {
        return new dev.codespire.orchestrator.TestRepositoryProjection() {
            @Override
            public Optional<String> summaryRefOf(String reviewId) {
                return Optional.of("sum-1");
            }

            @Override
            public Optional<PriorRun> priorRunFor(String reviewId) {
                return Optional.of(new PriorRun("head-1", "sum-1", findings));
            }
        };
    }

    /**
     * No cap configured — the posture every test in this class assumed before the spend gate existed, so
     * they keep testing what they were written to test. Varying it is {@link ConversationSpendCapTest}'s
     * job.
     */
    private static SpendGate uncappedGate() {
        return new SpendGate() {
            @Override
            public Decision decide() {
                return Decision.of(CapRefusal.allow());
            }
        };
    }

    private static ConversationLevels fixedLevel(ConversationLevel level) {
        return new ConversationLevels() {
            @Override
            public ConversationLevel effectiveLevel(ScmProvider provider) {
                return level;
            }

            @Override
            public int turnCap() {
                return 4;
            }

            @Override
            public int maxAttempts() {
                return 3;
            }

            @Override
            public long backoffBaseMs() {
                return 100L;
            }

            @Override
            public double backoffFactor() {
                return 2.0;
            }
        };
    }

    @Test
    void topLevelReplyRoutesToThePostedSummaryThread() {
        List<String> notes = new ArrayList<>();
        ConversationSaga saga = new ConversationSaga();
        saga.harnessReplies = new NoHarnessReplies();
        saga.reviewProviders = new ReviewProviderResolver() {
            @Override
            public Optional<ScmProvider> resolveForReview(String reviewId) {
                return Optional.of(githubProvider());
            }
        };
        saga.levels = fixedLevel(ConversationLevel.EXPLAIN);
        saga.threads = new ReviewThreadView() {
            @Override
            public int turnCount(String reviewId, ThreadRef thread) {
                assertEquals("sum-1", thread.value(), "turn count must key off the SUMMARY thread, not the comment");
                return 0;
            }

            @Override
            public boolean isOurThread(String reviewId, ThreadRef thread) {
                throw new AssertionError("topLevel routing must not consult inline thread ownership");
            }

            @Override
            public ThreadRef rootOf(String reviewId, ThreadRef thread) {
                throw new AssertionError("topLevel routing goes to the summary thread, not a root lookup");
            }
        };
        saga.workerCredentials = new WorkerCredentials() {
            @Override
            public String pack(ScmProvider p, String repositoryWorkspace) {
                return "packed:" + repositoryWorkspace;
            }
        };
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.spendable("llm-cred", "TEST-MODEL");
            }
        };
        saga.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
                notes.add(type);
            }
        };
        saga.projection = projectionWith(List.of());
        saga.promptTemplates = new WorkerPromptTemplates() {
            @Override
            public dev.codespire.contract.llm.PromptTemplate forKind(
                    dev.codespire.contract.llm.PromptKind kind, RepoRef repo) {
                return null;
            }
        };
        saga.spendGate = uncappedGate();

        Optional<ActionCommand> cmd = saga.planFollowUp(topLevelReply("review::acme/web#412"));

        assertTrue(cmd.isPresent(), "a topLevel reply with a posted summary is answered");
        ActionCommand.AnswerFollowUp answer =
                assertInstanceOf(ActionCommand.AnswerFollowUp.class, cmd.get());
        assertEquals("sum-1", answer.threadRef().value(), "the command threads onto the SUMMARY comment");
        assertEquals("555", answer.triggeringCommentId(), "the triggering id stays the author's own comment");
        assertEquals(Author.of("human-1", "alice", "Alice"), answer.replyAuthor(), "whom the posted answer mentions");
        assertFalse(notes.contains("skipped:AnswerFollowUp"));
    }

    /**
     * The prompt {@link ConversationSaga} resolves must be the one that actually reaches the command
     * — not merely resolved and discarded. {@code GenerateReview}/{@code AnswerFollowUp} both have
     * convenience constructors that silently default their prompt fields to null, so a future refactor
     * that switches to one would compile cleanly and disable every repo-scoped prompt customization
     * with nothing failing; every other test in this class stubs {@code promptTemplates} to always
     * return null, which cannot tell that apart from the value never being wired at all.
     */
    @Test
    void theResolvedPromptReachesTheAnswerFollowUpCommand() {
        ConversationSaga saga = new ConversationSaga();
        saga.harnessReplies = new NoHarnessReplies();
        saga.reviewProviders = new ReviewProviderResolver() {
            @Override
            public Optional<ScmProvider> resolveForReview(String reviewId) {
                return Optional.of(githubProvider());
            }
        };
        saga.levels = fixedLevel(ConversationLevel.EXPLAIN);
        saga.threads = new ReviewThreadView() {
            @Override
            public int turnCount(String reviewId, ThreadRef thread) {
                return 0;
            }
        };
        saga.workerCredentials = new WorkerCredentials() {
            @Override
            public String pack(ScmProvider p, String repositoryWorkspace) {
                return "packed:" + repositoryWorkspace;
            }
        };
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.spendable("llm-cred", "TEST-MODEL");
            }
        };
        saga.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
            }
        };
        saga.projection = projectionWith(List.of());
        // Only answers for the exact (kind, repo) this reply's command is expected to carry — a stub
        // that answered for every repo could not tell "the right value was passed through" from
        // "some value was passed through".
        saga.promptTemplates = new WorkerPromptTemplates() {
            @Override
            public dev.codespire.contract.llm.PromptTemplate forKind(
                    dev.codespire.contract.llm.PromptKind kind, RepoRef repo) {
                if (kind == dev.codespire.contract.llm.PromptKind.FOLLOWUP
                        && repo.equals(new RepoRef("acme", "web"))) {
                    return new dev.codespire.contract.llm.PromptTemplate(
                            kind, "TEST-CANARY-PERSONA", "TEST-CANARY-BODY {{diff}}");
                }
                return null;
            }
        };
        saga.spendGate = uncappedGate();

        Optional<ActionCommand> cmd = saga.planFollowUp(topLevelReply("review::acme/web#412"));

        ActionCommand.AnswerFollowUp answer =
                assertInstanceOf(ActionCommand.AnswerFollowUp.class, cmd.orElseThrow());
        assertEquals("TEST-CANARY-PERSONA", answer.followUpPrompt().system(),
                "the prompt WorkerPromptTemplates resolved must be the one the command carries");
    }

    /**
     * Bitbucket threads by immediate parent, so a reply to the bot's own answer arrives with THAT
     * answer's comment id as the threadRef. The saga must normalize it to the conversation root, so the
     * command, the turn count and the stored event all key off one id per conversation.
     */
    @Test
    void aReplyOnTheBotsAnswerIsNormalizedToTheConversationRoot() {
        ConversationSaga saga = new ConversationSaga();
        saga.harnessReplies = new NoHarnessReplies();
        saga.reviewProviders = new ReviewProviderResolver() {
            @Override
            public Optional<ScmProvider> resolveForReview(String reviewId) {
                return Optional.of(githubProvider());
            }
        };
        saga.levels = fixedLevel(ConversationLevel.INTERACTIVE);
        List<String> turnCountedOn = new ArrayList<>();
        saga.threads = new ReviewThreadView() {
            @Override
            public ThreadRef rootOf(String reviewId, ThreadRef thread) {
                return "answer-1".equals(thread.value()) ? new ThreadRef("finding-1") : thread;
            }

            @Override
            public boolean isOurThread(String reviewId, ThreadRef thread) {
                assertEquals("finding-1", thread.value(), "ownership is checked on the root");
                return true;
            }

            @Override
            public int turnCount(String reviewId, ThreadRef thread) {
                turnCountedOn.add(thread.value());
                return 0;
            }
        };
        saga.workerCredentials = new WorkerCredentials() {
            @Override
            public String pack(ScmProvider p, String repositoryWorkspace) {
                return "packed";
            }
        };
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.spendable("llm-cred", "TEST-MODEL");
            }
        };
        saga.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
            }
        };
        saga.projection = projectionWith(List.of());
        saga.promptTemplates = new WorkerPromptTemplates() {
            @Override
            public dev.codespire.contract.llm.PromptTemplate forKind(
                    dev.codespire.contract.llm.PromptKind kind, RepoRef repo) {
                return null;
            }
        };
        saga.spendGate = uncappedGate();

        AuthorReplied replyOnAnswer = new AuthorReplied(new RepoRef("acme", "web"), 412L,
                "review::acme/web#412", new ThreadRef("answer-1"), "c-99", "and the other errors?",
                Author.of("human-1", "alice", "Alice"), false);

        Optional<ActionCommand> cmd = saga.planFollowUp(replyOnAnswer);

        assertTrue(cmd.isPresent(), "a reply on the bot's own answer keeps the conversation going");
        ActionCommand.AnswerFollowUp answer =
                assertInstanceOf(ActionCommand.AnswerFollowUp.class, cmd.get());
        assertEquals("finding-1", answer.threadRef().value(),
                "the command targets the conversation root, not the answer comment it replied to");
        assertEquals("c-99", answer.triggeringCommentId(), "the triggering id stays the human's comment");
        assertEquals(List.of("finding-1"), turnCountedOn, "the turn cap counts on the root");
    }

    // --- the reply prompt's "belongs to another thread" list ---

    /**
     * The reply must carry the PR's OTHER findings so the prompt can rule them out, and must not
     * carry the one this very thread is about — listing a finding as "discussed elsewhere" inside
     * its own thread would tell the model to avoid the subject it was asked about.
     */
    @Test
    void theCommandCarriesTheOtherThreadsFindingsButNotThisThreadsOwn() {
        ConversationSaga saga = cappedThreadSaga(0, new ArrayList<>());
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.spendable("llm-cred", "TEST-MODEL");
            }
        };
        saga.projection = projectionWith(List.of(
                new PriorFinding("src/A.java", 10, Severity.BLOCKER, "this thread's own finding", "finding-1"),
                new PriorFinding("src/A.java", 20, Severity.MAJOR, "a different thread's finding", "finding-2"),
                // A finding whose inline post failed has no thread, so there is nothing to defer to.
                new PriorFinding("src/A.java", 30, Severity.MINOR, "never posted inline", null)));

        ActionCommand.AnswerFollowUp answer = assertInstanceOf(ActionCommand.AnswerFollowUp.class,
                saga.planFollowUp(inlineReply(List.of())).orElseThrow());

        assertEquals(1, answer.otherFindings().size(), "only findings owned by OTHER threads");
        assertEquals("finding-2", answer.otherFindings().getFirst().threadRef());
    }

    /** A PR with nothing posted yet has no other threads — and must not fail building the command. */
    @Test
    void anUnpostedReviewYieldsAnEmptyOtherThreadsList() {
        ConversationSaga saga = cappedThreadSaga(0, new ArrayList<>());
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.spendable("llm-cred", "TEST-MODEL");
            }
        };
        saga.projection = new dev.codespire.orchestrator.TestRepositoryProjection() {
            @Override
            public Optional<PriorRun> priorRunFor(String reviewId) {
                return Optional.empty();
            }
        };

        ActionCommand.AnswerFollowUp answer = assertInstanceOf(ActionCommand.AnswerFollowUp.class,
                saga.planFollowUp(inlineReply(List.of())).orElseThrow());

        assertTrue(answer.otherFindings().isEmpty());
    }

    // --- a thread the bot does not own, on a line it flagged (item 15) ---

    /** As {@link #cappedThreadSaga} but the thread is NOT ours, and {@code flaggedLoc} has a finding. */
    private static ConversationSaga foreignThreadSaga(String flaggedLoc) {
        ConversationSaga saga = cappedThreadSaga(0, new ArrayList<>());
        saga.threads = new ReviewThreadView() {
            @Override
            public ThreadRef rootOf(String reviewId, ThreadRef thread) {
                return thread;
            }

            @Override
            public boolean isOurThread(String reviewId, ThreadRef thread) {
                return false;
            }

            @Override
            public int turnCount(String reviewId, ThreadRef thread) {
                return 0;
            }
        };
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.spendable("llm-cred", "TEST-MODEL");
            }
        };
        saga.projection = new dev.codespire.orchestrator.TestRepositoryProjection() {
            @Override
            public Optional<PriorRun> priorRunFor(String reviewId) {
                return Optional.empty();
            }

            @Override
            public boolean hasOpenFindingAt(String reviewId, String loc) {
                return flaggedLoc != null && flaggedLoc.equals(loc);
            }
        };
        return saga;
    }

    private static AuthorReplied replyAt(String path, int line) {
        return new AuthorReplied(new RepoRef("acme", "web"), 412L, "review::acme/web#412",
                new ThreadRef("human-thread-1"), "c-1", "is this really a problem?",
                Author.of("human-1", "alice", "Alice"), false, List.of(),
                new ThreadLocation(path, line));
    }

    /**
     * A human starting a fresh thread ON a line the bot flagged used to get silence — the thread was
     * not the bot's and carried no mention, so neither eligibility branch opened. Commenting where the
     * reviewer raised something is almost always a response to it.
     */
    @Test
    void aThreadOnAFlaggedLineIsAnsweredWithoutOwnershipOrAMention() {
        Optional<ActionCommand> cmd =
                foreignThreadSaga("src/A.java:9").planFollowUp(replyAt("src/A.java", 9));

        ActionCommand.AnswerFollowUp answer =
                assertInstanceOf(ActionCommand.AnswerFollowUp.class, cmd.orElseThrow());
        assertEquals("human-thread-1", answer.threadRef().value(),
                "the answer goes where the human asked, not into the bot's own thread");
        assertFalse(answer.mentioned(), "engaged by the flagged line, not by a mention");
    }

    /** A thread on an UNflagged line is still left alone — this widens the gate by one line, not wholesale. */
    @Test
    void aThreadOnAnUnflaggedLineIsStillIgnored() {
        assertTrue(foreignThreadSaga("src/A.java:9")
                .planFollowUp(replyAt("src/A.java", 40)).isEmpty());
    }

    /** No location (a summary or plain comment) cannot match a finding, so nothing changes for it. */
    @Test
    void aForeignThreadWithNoLocationIsStillIgnored() {
        ConversationSaga saga = foreignThreadSaga("src/A.java:9");
        AuthorReplied noLocation = new AuthorReplied(new RepoRef("acme", "web"), 412L,
                "review::acme/web#412", new ThreadRef("human-thread-1"), "c-1", "hmm",
                Author.of("human-1", "alice", "Alice"), false, List.of(), null);
        assertTrue(saga.planFollowUp(noLocation).isEmpty());
    }

    // --- turn cap: a hand-off has to be visible to the person waiting in the thread ---

    /**
     * Builds a saga whose owned thread "finding-1" already has {@code priorTurns} turns. The LLM
     * credential fake throws: a cap notice is fixed text, so needing one would mean the notice path
     * had drifted into the paid answer path.
     */
    private static ConversationSaga cappedThreadSaga(int priorTurns, List<String> notes) {
        ConversationSaga saga = new ConversationSaga();
        saga.harnessReplies = new NoHarnessReplies();
        saga.reviewProviders = new ReviewProviderResolver() {
            @Override
            public Optional<ScmProvider> resolveForReview(String reviewId) {
                return Optional.of(githubProvider());
            }
        };
        saga.levels = fixedLevel(ConversationLevel.INTERACTIVE);
        saga.threads = new ReviewThreadView() {
            @Override
            public ThreadRef rootOf(String reviewId, ThreadRef thread) {
                return new ThreadRef("finding-1");
            }

            @Override
            public boolean isOurThread(String reviewId, ThreadRef thread) {
                return true;
            }

            @Override
            public int turnCount(String reviewId, ThreadRef thread) {
                return priorTurns;
            }
        };
        saga.workerCredentials = new WorkerCredentials() {
            @Override
            public String pack(ScmProvider p, String repositoryWorkspace) {
                return "packed:" + repositoryWorkspace;
            }
        };
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                throw new AssertionError("the cap notice is fixed text — it must not need an LLM credential");
            }
        };
        saga.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
                notes.add(type);
            }
        };
        saga.promptTemplates = new WorkerPromptTemplates() {
            @Override
            public dev.codespire.contract.llm.PromptTemplate forKind(
                    dev.codespire.contract.llm.PromptKind kind, RepoRef repo) {
                return null;
            }
        };
        saga.projection = projectionWith(List.of());
        saga.spendGate = uncappedGate();
        return saga;
    }

    private static AuthorReplied inlineReply(List<String> mentions) {
        return new AuthorReplied(new RepoRef("acme", "web"), 412L, "review::acme/web#412",
                new ThreadRef("finding-1"), "c-99", "and this one?",
                Author.of("human-1", "alice", "Alice"), false, mentions);
    }

    /**
     * The cap used to produce a dashboard note and nothing else, so the bot just went quiet — which
     * from inside the thread is indistinguishable from a lost webhook or a crash. It must hand off out
     * loud.
     */
    @Test
    void aCappedThreadPlansTheHandOffNoticeInsteadOfAnAnswer() {
        List<String> notes = new ArrayList<>();
        // fixedLevel caps at 4; four turns are already spent.
        Optional<ActionCommand> cmd = cappedThreadSaga(4, notes).planFollowUp(inlineReply(List.of()));

        assertTrue(cmd.isPresent(), "reaching the cap must still emit something — silence is not a hand-off");
        ActionCommand.NotifyTurnCap notice =
                assertInstanceOf(ActionCommand.NotifyTurnCap.class, cmd.get());
        assertEquals("finding-1", notice.threadRef().value(), "the notice posts on the conversation root");
        assertEquals(4, notice.turnCap(), "the notice states the cap it actually hit");
        assertEquals("packed:acme", notice.scmCredential(), "the worker needs the SCM credential to post");
        assertNull(notice.llmCredential(), "no LLM call — the notice is fixed text");
        assertTrue(notes.contains("conversation:cap"), "the dashboard note stays alongside the reply");
    }

    /** An @-mention past the cap is a person asking directly, so it gets a real answer, not the notice. */
    @Test
    void aMentionPastTheCapPlansARealAnswerNotTheNotice() {
        ConversationSaga saga = cappedThreadSaga(4, new ArrayList<>());
        // The mention override takes the paid path, so this saga needs a working LLM credential.
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.spendable("llm-cred", "TEST-MODEL");
            }
        };

        Optional<ActionCommand> cmd = saga.planFollowUp(inlineReply(List.of("code-spire")));

        ActionCommand.AnswerFollowUp answer =
                assertInstanceOf(ActionCommand.AnswerFollowUp.class, cmd.orElseThrow(),
                        "a direct mention past the cap is answered, not handed off again");
        assertTrue(answer.mentioned(), "the command records that a mention is what let this through");
    }

    // --- the pre-spend guard on the paid follow-up call ---

    /**
     * A follow-up is a paid call and had no priceability guard, while the review path refused one.
     * ADR-023 argued this path was safe by construction — the registry refuses an unpriceable provider —
     * but V30 creates rateless models directly in SQL, so an upgraded deployment refuses new reviews
     * while an author replying in a live thread still makes the bot spend, up to the turn cap or
     * unbounded once it is @-mentioned.
     *
     * <p>The refusal must be VISIBLE on both surfaces. Going quiet is the failure mode this project has
     * already been burned by (the turn cap posted nothing and only noted it), so the timeline names the
     * model and the dashboard note names the fix.
     */
    @Test
    void anUnpriceableDefaultModelRefusesToAnswerAndSaysWhy() {
        List<String> types = new ArrayList<>();
        List<String> details = new ArrayList<>();
        List<String> dashboardNotes = new ArrayList<>();
        ConversationSaga saga = cappedThreadSaga(0, types);
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.notPriceable("TEST-RATELESS-MODEL");
            }
        };
        saga.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
                types.add(type);
                details.add(detail);
            }
        };
        saga.projection = new dev.codespire.orchestrator.TestRepositoryProjection() {
            /** Read for the reply's off-limits list before the credential check (step 7); the real one opens a database. */
            @Override
            public Optional<PriorRun> priorRunFor(String reviewId) {
                return Optional.empty();
            }

            @Override
            public void setNote(String reviewId, String note) {
                dashboardNotes.add(note);
            }
        };

        Optional<ActionCommand> cmd = saga.planFollowUp(inlineReply(List.of()));

        assertTrue(cmd.isEmpty(), "an unpriceable model must not produce a paid AnswerFollowUp");
        assertTrue(types.contains("skipped:AnswerFollowUp"), "the skip belongs on the timeline");
        assertTrue(details.stream().anyMatch(d -> d.contains("TEST-RATELESS-MODEL")),
                "the note must name the model rather than just report a skip: " + details);
        assertTrue(dashboardNotes.stream().anyMatch(n -> n.contains("Settings")),
                "and the dashboard must name the fix: " + dashboardNotes);
    }

    /** No default provider at all takes the same visible path, not a silent one. */
    @Test
    void noDefaultLlmProviderRefusesToAnswerAndSaysWhy() {
        List<String> types = new ArrayList<>();
        List<String> dashboardNotes = new ArrayList<>();
        ConversationSaga saga = cappedThreadSaga(0, types);
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.noDefaultProvider();
            }
        };
        saga.projection = new dev.codespire.orchestrator.TestRepositoryProjection() {
            /** Read for the reply's off-limits list before the credential check (step 7); the real one opens a database. */
            @Override
            public Optional<PriorRun> priorRunFor(String reviewId) {
                return Optional.empty();
            }

            @Override
            public void setNote(String reviewId, String note) {
                dashboardNotes.add(note);
            }
        };

        assertTrue(saga.planFollowUp(inlineReply(List.of())).isEmpty());
        assertTrue(types.contains("skipped:AnswerFollowUp"));
        assertTrue(dashboardNotes.stream().anyMatch(n -> n.contains("Settings → AI providers")),
                "the operator has to be told which page fixes it: " + dashboardNotes);
    }

    // --- the review's repository decides which provider a reply spends ---

    /**
     * A reply spends the credential resolved for its review's repository, under the slot its charge is filed under:
     * the thread and the comment it answers. Under another slot the charge would not find the key that paid.
     */
    @Test
    void aReplySpendsTheCredentialResolvedForItsReview() {
        List<String> resolvedFor = new ArrayList<>();
        ConversationSaga saga = cappedThreadSaga(0, new ArrayList<>());
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                resolvedFor.add(reviewId + "|" + keySlot);
                return DefaultLlm.spendable("TEST-REPOSITORY-CRED-" + reviewId, "TEST-MODEL");
            }
        };

        Optional<ActionCommand> cmd = saga.planFollowUp(inlineReply(List.of()));

        ActionCommand.AnswerFollowUp answer =
                assertInstanceOf(ActionCommand.AnswerFollowUp.class, cmd.orElseThrow());
        assertEquals("TEST-REPOSITORY-CRED-review::acme/web#412", answer.llmCredential(),
                "the reply must carry the credential resolved for its own review");
        assertEquals(List.of("review::acme/web#412|finding-1:c-99"), resolvedFor,
                "resolved once, for the thread's review and this turn");
    }

    /** A provider with no key that can pay refuses the reply in its own thread, as a spend cap does. */
    @Test
    void aProviderWithNoUsableKeyRefusesTheReplyAndSaysWhy() {
        String note = threadLineOfARefusedReply(DefaultLlm.noUsableKey("TEST-PROVIDER-KEYLESS"));

        assertTrue(note.contains("TEST-PROVIDER-KEYLESS") && note.contains("API key"), note);
    }

    @Test
    void aSpentKeyBudgetRefusesTheReplyAndNamesTheDate() {
        String note = threadLineOfARefusedReply(DefaultLlm.keyBudgetReached("TEST-PROVIDER-SPENT",
                java.time.Instant.parse("2027-01-01T00:00:00Z")));

        assertTrue(note.contains("TEST-PROVIDER-SPENT") && note.contains("2027-01-01 00:00 UTC"), note);
    }

    /** The line names the thread and the comment. The review's note stays: it would outlive the refusal. */
    private String threadLineOfARefusedReply(DefaultLlm refused) {
        List<String> types = new ArrayList<>();
        List<EventLine> lines = new ArrayList<>();
        ConversationSaga saga = cappedThreadSaga(0, types);
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return refused;
            }
        };
        saga.projection = new dev.codespire.orchestrator.TestRepositoryProjection() {
            /** Read for the reply's off-limits list before the credential check (step 7); the real one opens a database. */
            @Override
            public Optional<PriorRun> priorRunFor(String reviewId) {
                return Optional.empty();
            }

            @Override
            public void setNote(String reviewId, String note) {
                throw new AssertionError("a refused reply must not change the note of its review: " + note);
            }

            @Override
            public void appendEvent(EventLine line) {
                lines.add(line);
            }
        };

        assertTrue(saga.planFollowUp(inlineReply(List.of())).isEmpty(), "no paid reply without a key");
        assertEquals(List.of("refused:AnswerFollowUp"), types);
        assertEquals(1, lines.size(), lines.toString());
        EventLine line = lines.getFirst();
        assertEquals("FollowUpRefused", line.type());
        assertEquals("finding-1", line.threadRef());
        assertEquals("c-99", line.commentId());
        return line.detail();
    }

    /** A switched-off named provider refuses the reply and names the provider; it never falls back. */
    @Test
    void aSwitchedOffRepositoryProviderRefusesTheReplyAndNamesIt() {
        List<String> types = new ArrayList<>();
        List<String> dashboardNotes = new ArrayList<>();
        ConversationSaga saga = cappedThreadSaga(0, types);
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.repositoryProviderOff("TEST-PROVIDER-OFF");
            }
        };
        saga.projection = new dev.codespire.orchestrator.TestRepositoryProjection() {
            /** Read for the reply's off-limits list before the credential check (step 7); the real one opens a database. */
            @Override
            public Optional<PriorRun> priorRunFor(String reviewId) {
                return Optional.empty();
            }

            @Override
            public void setNote(String reviewId, String note) {
                dashboardNotes.add(note);
            }
        };

        assertTrue(saga.planFollowUp(inlineReply(List.of())).isEmpty(),
                "a switched-off provider must not fall back to the default");
        assertTrue(types.contains("skipped:AnswerFollowUp"));
        assertTrue(dashboardNotes.stream().anyMatch(n -> n.contains("TEST-PROVIDER-OFF")),
                "the dashboard must name the provider that is switched off: " + dashboardNotes);
    }

    @Test
    void blankBotAccountIdFailsClosedBeforeAnyThreadResolution() {
        List<String> notes = new ArrayList<>();
        List<String> details = new ArrayList<>();
        ConversationSaga saga = new ConversationSaga();
        saga.harnessReplies = new NoHarnessReplies();
        saga.reviewProviders = new ReviewProviderResolver() {
            @Override
            public Optional<ScmProvider> resolveForReview(String reviewId) {
                return Optional.of(new ScmProvider(UUID.randomUUID(), "GH", "github", "https://x",
                        "bearer", null, "secret", "", true, List.of(), "code-spire", "EXPLAIN",
                        ProviderRole.REVIEWER));
            }
        };
        saga.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
                notes.add(type);
                details.add(detail);
            }
        };
        saga.threads = new ReviewThreadView() {
            @Override
            public int turnCount(String reviewId, ThreadRef thread) {
                throw new AssertionError("blank bot identity must short-circuit before thread resolution");
            }

            @Override
            public boolean isOurThread(String reviewId, ThreadRef thread) {
                throw new AssertionError("blank bot identity must short-circuit before thread resolution");
            }
        };
        saga.projection = new dev.codespire.orchestrator.TestRepositoryProjection() {
            @Override
            public Optional<String> summaryRefOf(String reviewId) {
                throw new AssertionError("blank bot identity must short-circuit before summary lookup");
            }
        };

        Optional<ActionCommand> cmd = saga.planFollowUp(topLevelReply("review::acme/web#412"));

        assertTrue(cmd.isEmpty(), "blank botAccountId must fail closed with no command");
        assertTrue(notes.contains("skipped:AnswerFollowUp"));
        assertTrue(details.contains("bot identity unknown — re-save the provider to resolve it"));
    }

    @Test
    void topLevelReplyWithNoPostedSummaryIsSkippedWithATimelineNote() {
        List<String> notes = new ArrayList<>();
        ConversationSaga saga = new ConversationSaga();
        saga.harnessReplies = new NoHarnessReplies();
        saga.reviewProviders = new ReviewProviderResolver() {
            @Override
            public Optional<ScmProvider> resolveForReview(String reviewId) {
                return Optional.of(githubProvider());
            }
        };
        saga.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
                notes.add(type);
            }
        };
        saga.projection = new dev.codespire.orchestrator.TestRepositoryProjection() {
            @Override
            public Optional<String> summaryRefOf(String reviewId) {
                return Optional.empty();
            }
        };

        Optional<ActionCommand> cmd = saga.planFollowUp(topLevelReply("review::acme/web#412"));

        assertTrue(cmd.isEmpty(), "no posted summary to converse on -> no command");
        assertTrue(notes.contains("skipped:AnswerFollowUp"));
    }
}
