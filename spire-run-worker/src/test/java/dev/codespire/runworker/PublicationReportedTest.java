package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Silence of a publisher that ran after its agent is "unknown", never "nothing was pushed". */
class PublicationReportedTest {

    private final PublisherOutcome outcome = new PublisherOutcome();

    @Test
    void aPublisherThatDidNotSayHowItEndedReportedNothing() {
        outcome.accept("TEST-plain text");
        outcome.accept("{\"event\":\"TEST-unknown\"}");
        outcome.accept("{\"event\":\"failed\",\"cause\":\"BUNDLE_UNREADABLE\",\"detail\":\"TEST\"}");

        assertFalse(outcome.publicationReported());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"event\":\"nothing_to_publish\"}",
        "{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST\",\"changed\":[]}",
        "{\"event\":\"failed\",\"cause\":\"PUSH_REJECTED\",\"detail\":\"TEST\"}",
        "{\"event\":\"gate_refused\",\"blocked\":[{\"path\":\"TEST\",\"kind\":\"ADDED\"}],\"changed\":[]}"})
    void everyEndOfAPublicationIsAReport(String line) {
        outcome.accept(line);

        assertTrue(outcome.publicationReported());
    }

    /** A bundle nobody could read is not an end either: a later one may have been pushed. */
    @Test
    void onlyASettledEndSaysWhetherACommitWasPushed() {
        assertNull(outcome.pushed());
        outcome.accept("{\"event\":\"failed\",\"cause\":\"BUNDLE_UNREADABLE\",\"detail\":\"TEST\"}");
        assertNull(outcome.pushed());

        outcome.accept("{\"event\":\"nothing_to_publish\"}");

        assertEquals(false, outcome.pushed());
    }

    /** The first checkpoint is on the branch, whatever the forge said to the second. */
    @Test
    void anEarlierPushStaysAPush() {
        outcome.accept("{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST\",\"changed\":[]}");
        outcome.accept("{\"event\":\"failed\",\"cause\":\"PUSH_REJECTED\",\"detail\":\"TEST\"}");

        assertEquals(true, outcome.pushed());
    }

    /** A failure at one checkpoint says nothing of the one before, and the line of an earlier push can be lost. */
    @Test
    void aFailureAloneDoesNotSayThatNothingWasPushed() {
        outcome.accept("{\"event\":\"failed\",\"cause\":\"PUSH_REJECTED\",\"detail\":\"TEST\"}");

        assertNull(outcome.pushed());
    }

    @Test
    void aFailureSaysItselfWhetherAnEarlierPushWasMade() {
        PublisherOutcome none = new PublisherOutcome();
        none.accept("{\"event\":\"failed\",\"cause\":\"PUSH_REJECTED\",\"detail\":\"TEST\",\"pushedBefore\":false}");
        outcome.accept("{\"event\":\"failed\",\"cause\":\"PUSH_REJECTED\",\"detail\":\"TEST\",\"pushedBefore\":true}");

        assertEquals(false, none.pushed());
        assertEquals(true, outcome.pushed());
        assertEquals(Optional.empty(), outcome.pushedRef(), "nobody saw the ref, so none is made up");
    }

    /** The publisher reads on after it, so what it had pushed by then settles nothing yet. */
    @Test
    void anUnreadableBundleBeforeAnyPushSettlesNothing() {
        outcome.accept("{\"event\":\"failed\",\"cause\":\"BUNDLE_UNREADABLE\",\"detail\":\"TEST\",\"pushedBefore\":false}");

        assertNull(outcome.pushed());
    }

    /** The runtime adds its own cause when it could not read the end, and then the publisher may have pushed after all. */
    @Test
    void anEndThatNobodyReadUnsettlesASilentStore() {
        outcome.accept("{\"event\":\"failed\",\"cause\":\"STORE_UNAVAILABLE\",\"detail\":\"TEST\",\"pushedBefore\":false}");
        assertEquals(false, outcome.pushed());

        outcome.accept("{\"event\":\"failed\",\"cause\":\"PUBLICATION_UNKNOWN\",\"detail\":\"TEST\"}");

        assertNull(outcome.pushed());
    }

    @Test
    void nothingToPublishIsNeitherAPushNorAFailure() {
        outcome.accept("{\"event\":\"nothing_to_publish\"}");

        assertEquals(Optional.empty(), outcome.pushedRef());
        assertEquals(Optional.empty(), outcome.failureCause());
    }
}
