package dev.codespire.contract.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.codespire.contract.work.HarnessPayer;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Work that a run worker gave back, as it travels on {@code cs.run-results} (artyomsv/code-spire#680). */
class RunWorkHeldElsewhereWireTest {

    private static final UUID ATTEMPT = UUID.fromString("00000000-0000-0000-0000-000000000680");
    private static final RunResult GIVEN_BACK =
            new RunWorkHeldElsewhere("TEST-step-2", ATTEMPT, "TEST-step-1", "docker:TEST-a", Instant.EPOCH)
                    .toSendOf(Instant.EPOCH.plusSeconds(1)).inOrder(7L);
    private static final String WIRE = "{\"type\":\"RunWorkHeldElsewhere\",\"runId\":\"TEST-step-2\","
            + "\"attemptId\":\"00000000-0000-0000-0000-000000000680\",\"heldRunId\":\"TEST-step-1\",\"place\":\"docker:TEST-a\","
            + "\"expiresAt\":\"1970-01-01T00:00:00Z\",\"dispatchedAt\":\"1970-01-01T00:00:01Z\",\"placeOrder\":7}";

    private final ObjectMapper mapper = JsonMapper.builder().addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    @Test
    void itTravelsUnderItsOwnName() throws Exception {
        assertEquals(mapper.readTree(WIRE), mapper.readTree(mapper.writerFor(RunResult.class).writeValueAsString(GIVEN_BACK)));
        assertEquals(GIVEN_BACK, mapper.readValue(WIRE, RunResult.class));
    }

    /** One on the topic from before the two fields. Nobody may take it for the answer to a known send. */
    @Test
    void anOlderOneNamesNoSendOfABuildAndNoOrder() throws Exception {
        String older = WIRE.replace(",\"dispatchedAt\":\"1970-01-01T00:00:01Z\",\"placeOrder\":7", "");

        assertEquals(new RunWorkHeldElsewhere("TEST-step-2", ATTEMPT, "TEST-step-1", "docker:TEST-a", Instant.EPOCH),
                mapper.readValue(older, RunResult.class));
    }

    /** Nothing ran, so nobody pays. */
    @Test
    void itNamesNoPayer() {
        assertSame(GIVEN_BACK, GIVEN_BACK.withPayer(new HarnessPayer("TEST-member", 1)));
    }

    @Test
    void itNamesTheBuildAndItsPlace() {
        assertThrows(NullPointerException.class, () -> new RunWorkHeldElsewhere("TEST-run", ATTEMPT, null, "docker:TEST-a", null));
        assertThrows(NullPointerException.class, () -> new RunWorkHeldElsewhere("TEST-run", ATTEMPT, "TEST-held", null, null));
    }
}
