package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** When a claim asks the broker for the partitions. The case of a specification is in {@link FactoryQueueKindsIT}. */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryTopicQuestionIT extends FactoryQueueFixture {

    /** The number of the first item of {@link #buildsWait}. */
    private static final int TICKET = 81;

    /** One entry for each question. */
    private final List<String> questions = new ArrayList<>();

    private void theBrokerSays(KnownPartitions known) {
        QuarkusMock.installMockForType(TestTopics.asked(() -> questions.add(momentOfTheQuestion(TICKET)), known), WorkTopic.class);
    }

    @Test
    void aBuildAsksAfterItsTicketWasReadAndBeforeItsClaim() throws Exception {
        buildsWait(1);
        theBrokerSays(new KnownPartitions(PARTITIONS));
        forge.resetRequests();

        assertTrue(builds.dispatch(turnOfAPass(attempt(items.getFirst()))));

        assertEquals(List.of("after the ticket, outside the claim"), questions);
    }

    @Test
    void aCheckAsksBeforeItsClaim() throws Exception {
        buildsWait(1);
        dispatcher.drain();
        checkpoint(heldCommands.getFirst());
        theBrokerSays(new KnownPartitions(PARTITIONS));

        assertTrue(checks.dispatch(turnOfAPass(attempt(items.getFirst()))));

        assertEquals(1, questions.size());
        assertTrue(questions.getFirst().endsWith("outside the claim"), questions.getFirst());
    }

    /** A silent broker would cost the pass two seconds for each of them. */
    @Test
    void aBuildThatIsHeldBackAsksNothing() throws Exception {
        buildsWait(1);
        QuarkusMock.installMockForType(new WorkRetryStores() {
            @Override
            boolean holdsBack(String itemId, UUID held) {
                return true;
            }
        }, WorkRetryStores.class);
        theBrokerSays(new KnownPartitions(PARTITIONS));

        assertFalse(builds.dispatch(turnOfAPass(attempt(items.getFirst()))));

        assertEquals(List.of(), questions);
    }

    @Test
    void aSilentBrokerIsAskedOnceInAPassAndAgainInTheNextOne() throws Exception {
        workerWithSlots(5);
        buildsWait(2);
        theBrokerSays(KnownPartitions.UNKNOWN);

        queue.pass();
        assertEquals(2, heldCommands.size(), "both reached their claim");
        assertEquals(1, questions.size());

        buildsWait(1);
        queue.pass();
        assertEquals(3, heldCommands.size());
        assertEquals(2, questions.size());
    }
}
