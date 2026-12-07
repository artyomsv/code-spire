package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.llm.HarnessRuleInputs;
import dev.codespire.worker.pipeline.FindingMerge.AgentAnswer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.COMMIT;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REPO;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REVIEW_ID;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.ROUND;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.answer;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.finish;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.prepareReview;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review of PR #506 (mole): each separate entry fills its own rules budget, so each has its own notes on files not
 * sent. They are stored per entry and the merge carries every entry's; the single run keeps the round's notes.
 */
class HarnessAgentNotesTest {

    /** A rule file that leaves too little of the 96 KiB rules budget for any repository agent. */
    private static final ContextItem BIG_RULE = new ContextItem(ContextItem.RULE, ".codespire",
            "x".repeat(96 * 1024 - 400), null);

    private static final String DB_NOT_SENT = "`.codespire.d/db.md` was not sent: the rule files given to one review "
            + "are at most 96 KiB together.";

    private static final String API_NOT_SENT = "`.codespire.d/api.md` was not sent: the rule files given to one review "
            + "are at most 96 KiB together.";

    private HarnessReviewWorkerFixture fx;

    @BeforeEach
    void setUp() {
        fx = new HarnessReviewWorkerFixture();
    }

    private static ContextItem agent(String name) {
        return new ContextItem(ContextItem.AGENT, ".codespire.d/" + name + ".md",
                "---\nkind: agent\nname: " + name + "\n---\nTEST check " + name + ".", null);
    }

    private static PrepareHarnessReview prepareEntry(String ref, String agent) {
        return new PrepareHarnessReview(REVIEW_ID, REPO, 7, COMMIT, ref, null, null, ROUND,
                ReviewRunBinding.Kind.REVIEW, null, new ReviewAgents(ROUND, ReviewDepth.STANDARD, 4).withSeparateRuns(),
                null).withEntry(HarnessAgentEntry.of(agent, 1));
    }

    private ReviewResult preparedAndFinished(String ref, String agent) throws Exception {
        fx.worker.prepare(prepareEntry(ref, agent));
        HarnessAgentEntry entry = HarnessAgentEntry.of(agent, 1);
        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer("", "")).withEntry(entry));
        String key = HarnessAgentClaims.keyOf(agent, ROUND);
        return fx.worker.agentReviews.read(fx.idempotency.postedFor(REVIEW_ID, COMMIT).get(key),
                AgentReviewWorker.aad(REVIEW_ID, COMMIT, key));
    }

    @Test
    void theMergeCarriesEveryEntrysNotesOnFilesNotSent() throws Exception {
        String ref = fx.contextRef(List.of(BIG_RULE, agent("db"), agent("api")));

        ReviewResult db = preparedAndFinished(ref, "db");
        ReviewResult api = preparedAndFinished(ref, "api");
        List<String> merged = FindingMerge.merge(List.of(new AgentAnswer("db", db), new AgentAnswer("api", api)),
                List.of()).ruleNotes();

        assertTrue(merged.contains(DB_NOT_SENT), merged.toString());
        assertTrue(merged.contains(API_NOT_SENT), merged.toString());
        assertFalse(api.ruleNotes().contains(DB_NOT_SENT), "an entry carries its own notes, not the first entry's");
    }

    @Test
    void theSingleRunKeepsTheRoundsNotes() throws Exception {
        List<ContextItem> context = List.of(BIG_RULE, agent("db"));

        fx.worker.prepare(prepareReview(fx.contextRef(context)));
        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer("", "")));

        List<String> notes = fx.last(HarnessReviewGenerated.class).result().ruleNotes();
        assertEquals(HarnessRuleInputs.rules(context).notes(), notes);
        assertTrue(notes.contains(DB_NOT_SENT), notes.toString());
    }
}
