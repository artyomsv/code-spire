package dev.codespire.contract.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.work.HarnessPayer;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Work that a run worker gave back, as it travels on {@code cs.run-results} (artyomsv/code-spire#680). */
class RunWorkHeldElsewhereWireTest {

    private static final UUID ATTEMPT = UUID.fromString("00000000-0000-0000-0000-000000000680");
    private static final RunResult GIVEN_BACK =
            new RunWorkHeldElsewhere("TEST-step-2", ATTEMPT, "TEST-step-1", "docker:TEST-a");
    private static final String WIRE = "{\"type\":\"RunWorkHeldElsewhere\",\"runId\":\"TEST-step-2\","
            + "\"attemptId\":\"00000000-0000-0000-0000-000000000680\",\"heldRunId\":\"TEST-step-1\",\"place\":\"docker:TEST-a\"}";

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void itTravelsUnderItsOwnName() throws Exception {
        assertEquals(mapper.readTree(WIRE), mapper.readTree(mapper.writerFor(RunResult.class).writeValueAsString(GIVEN_BACK)));
        assertEquals(GIVEN_BACK, mapper.readValue(WIRE, RunResult.class));
    }

    /** Nothing ran, so nobody pays. */
    @Test
    void itNamesNoPayer() {
        assertSame(GIVEN_BACK, GIVEN_BACK.withPayer(new HarnessPayer("TEST-member", 1)));
    }

    @Test
    void itNamesTheBuildAndItsPlace() {
        assertThrows(NullPointerException.class, () -> new RunWorkHeldElsewhere("TEST-run", ATTEMPT, null, "docker:TEST-a"));
        assertThrows(NullPointerException.class, () -> new RunWorkHeldElsewhere("TEST-run", ATTEMPT, "TEST-held", null));
    }
}
