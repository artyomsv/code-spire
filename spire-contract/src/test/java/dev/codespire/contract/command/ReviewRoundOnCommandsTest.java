package dev.codespire.contract.command;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The review round rides three commands (round-aware re-review, slice 1). A command from an orchestrator that
 * predates rounds carries none and is reviewed as today (Review Focus 2).
 */
class ReviewRoundOnCommandsTest {

    private static final RepoRef REPO = new RepoRef("TEST-work", "app");
    private static final ReviewRound ROUND = new ReviewRound(4, 3, 6, true);

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static GenerateReview generate() {
        return new GenerateReview("TEST-r-1", REPO, 5L, "sha", "ctx", 1, null, null, null);
    }

    private static MergeFindings merge() {
        return new MergeFindings("TEST-r-1", REPO, 5L, "sha", 2, List.of(""), null, null, null, null);
    }

    private static FinishHarnessReview finish() {
        return new FinishHarnessReview("TEST-r-1", REPO, 5L, "sha", 2, ReviewRunBinding.Kind.REVIEW, "{}", null,
                null);
    }

    private static ActionCommand.GenerateAgentReview agent() {
        return new ActionCommand.GenerateAgentReview("TEST-r-1", REPO, 5L, "sha", 2, "security", 1, "ctx", null, null,
                null, null, null, null, "TEST-scm", "TEST-llm", false);
    }

    @Test
    void anAgentCallCarriesItsRoundThroughReplayAndTheWire() throws Exception {
        assertNull(agent().reviewRound());
        assertEquals(agent(), agent().withReviewRound(ROUND).withReviewRound(null));
        assertEquals(ROUND, agent().withReviewRound(ROUND).toReplay().reviewRound());
        ActionCommand command = agent().withReviewRound(ROUND);
        ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(command));
        assertEquals(command, mapper.treeToValue(json, ActionCommand.class));
        json.remove("reviewRound");
        assertNull(((ActionCommand.GenerateAgentReview) mapper.treeToValue(json, ActionCommand.class)).reviewRound());
    }

    @Test
    void theShorterConstructorsCarryNoRound() {
        assertNull(generate().reviewRound());
        assertNull(merge().reviewRound());
        assertNull(finish().reviewRound());
    }

    @Test
    void theWitherKeepsEveryOtherComponent() {
        assertEquals(generate(), generate().withReviewRound(ROUND).withReviewRound(null));
        assertEquals(merge(), merge().withReviewRound(ROUND).withReviewRound(null));
        assertEquals(finish(), finish().withReviewRound(ROUND).withReviewRound(null));
        assertEquals(ROUND, merge().withReviewRound(ROUND).withHarness().reviewRound());
        assertEquals(ROUND, generate().withReviewRound(ROUND).withAgents(null).reviewRound());
        assertEquals(ROUND, finish().withReviewRound(ROUND).withEntry(null).reviewRound());
    }

    @Test
    void theRoundSurvivesTheWireWithoutItsMode() throws Exception {
        for (ActionCommand command : List.of(generate().withReviewRound(ROUND), merge().withReviewRound(ROUND),
                finish().withReviewRound(ROUND))) {
            ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(command));
            assertFalse(json.get("reviewRound").has("mode"), command.getClass().getSimpleName());
            assertFalse(json.get("reviewRound").has("majorBlocks"), command.getClass().getSimpleName());
            assertFalse(json.get("reviewRound").has("blockersOnly"), command.getClass().getSimpleName());
            ActionCommand back = mapper.treeToValue(json, ActionCommand.class);
            assertEquals(command, back);
        }
    }

    @Test
    void aCommandWithoutTheFieldReadsAsNoRound() throws Exception {
        for (ActionCommand command : List.of(generate().withReviewRound(ROUND), merge().withReviewRound(ROUND),
                finish().withReviewRound(ROUND))) {
            ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(command));
            json.remove("reviewRound");
            ActionCommand back = mapper.treeToValue(json, ActionCommand.class);
            ReviewRound round = switch (back) {
                case GenerateReview g -> g.reviewRound();
                case MergeFindings m -> m.reviewRound();
                case FinishHarnessReview f -> f.reviewRound();
                default -> throw new AssertionError(back);
            };
            assertNull(round, command.getClass().getSimpleName());
        }
    }
}
