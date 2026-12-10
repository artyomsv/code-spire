package dev.codespire.contract.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The prior run's closed findings (declined findings) on the wire. */
class DecidedPriorRunTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void decidedFindingsRoundTrip() throws Exception {
        PriorRun prior = new PriorRun("aaa111", "summary-9", List.of()).withDecided(List.of(new DecidedFinding(
                "src/A.java", 7, Severity.MAJOR, "TEST leak", FindingVerdict.Status.ACKNOWLEDGED, "TEST reason")));

        assertEquals(prior, mapper.readValue(mapper.writeValueAsString(prior), PriorRun.class));
    }

    @Test
    void aPriorRunFromBeforeDecidedReadsAsNone() throws Exception {
        String legacy = """
                {"headCommit":"aaa111","summaryThreadRef":"summary-9","findings":[]}""";

        assertTrue(mapper.readValue(legacy, PriorRun.class).decided().isEmpty());
    }

    @Test
    void theThreeArgConstructorHasNoDecidedFinding() {
        assertTrue(new PriorRun("aaa111", null, null).decided().isEmpty());
    }
}
