package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RunCredentialObservedTest {

    private static final Instant AT = Instant.parse("1970-01-01T00:00:00Z");

    @Test
    void refusesAnUnboundedOrMalformedReport() {
        Map<String, Double> seventeen = new HashMap<>();
        for (int i = 0; i < 17; i++) {
            seventeen.put("n" + i, 1.0);
        }
        assertThrows(IllegalArgumentException.class, () -> new RunResult.RunCredentialObserved("TEST-run-1", AT, seventeen));
        assertThrows(IllegalArgumentException.class,
                () -> new RunResult.RunCredentialObserved("TEST-run-1", AT, Map.of("X", 1.0)));
        assertThrows(IllegalArgumentException.class,
                () -> new RunResult.RunCredentialObserved("TEST-run-1", AT, Map.of("used", Double.NaN)));
        assertThrows(IllegalArgumentException.class,
                () -> new RunResult.RunCredentialObserved("TEST-run-1", AT, Map.of("used", -1.0)));
    }

    @Test
    void roundTripsThroughTheWireFormat() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        RunResult observed = new RunResult.RunCredentialObserved("TEST-run-1", AT, Map.of("used-percent", 12.5));

        assertEquals(observed, mapper.readValue(mapper.writeValueAsString(observed), RunResult.class));
    }
}
