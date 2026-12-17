package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    @Test
    void nothingToPublishIsNeitherAPushNorAFailure() {
        outcome.accept("{\"event\":\"nothing_to_publish\"}");

        assertEquals(Optional.empty(), outcome.pushedRef());
        assertEquals(Optional.empty(), outcome.failureCause());
    }
}
