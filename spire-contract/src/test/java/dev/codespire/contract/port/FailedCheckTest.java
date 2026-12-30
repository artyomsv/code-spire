package dev.codespire.contract.port;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FailedCheckTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void olderFailuresWithoutHandlesRemainOrdinaryChecks() throws Exception {
        FailedCheck old = mapper.readValue("""
                {"name":"ci","conclusion":"failure","title":"report","summary":"","annotations":[]}
                """, FailedCheck.class);
        assertFalse(old.commitStatus());
        assertFalse(old.describedStatus());
        assertEquals(new FailedCheck("ci", "failure", "report", "", List.of()), old);
        assertEquals(new FailedCheck("ci", "failure", "report", "", List.of(), null), old);
        assertEquals(new FailedCheck("ci", "failure", "report", "", List.of(), null, null), old);
    }

    @Test
    void statusEvidenceRoundTripsWithoutAppearingInDiagnostics() throws Exception {
        FailedCheck status = new FailedCheck("ci", "failure", "private report", "", List.of()).asCommitStatus();
        assertEquals(status, mapper.readValue(mapper.writeValueAsBytes(status), FailedCheck.class));
        assertEquals(true, status.describedStatus());
        assertFalse(new FailedCheck("ci", "failure", "  ", "", List.of()).asCommitStatus().describedStatus());
        assertFalse(new FailedCheck("ci", "failure", null, "", List.of()).asCommitStatus().describedStatus());
        assertFalse(status.toString().contains("private report"));
    }
}
