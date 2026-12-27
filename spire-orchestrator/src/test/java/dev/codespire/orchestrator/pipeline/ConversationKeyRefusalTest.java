package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.PriorRun;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.readmodel.EventLine;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static dev.codespire.orchestrator.pipeline.ConversationSagaTest.cappedThreadSaga;
import static dev.codespire.orchestrator.pipeline.ConversationSagaTest.inlineReply;

/**
 * A reply that no key can pay for is refused in its own thread, and the line says why. No CDI container, as in
 * {@link ConversationSagaTest}.
 */
class ConversationKeyRefusalTest {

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
}
