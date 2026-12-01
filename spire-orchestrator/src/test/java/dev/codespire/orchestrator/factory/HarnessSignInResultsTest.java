package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.codespire.contract.event.HarnessSignInResult;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The progress result on the wire, and a record with no payload on the consumer. Plain unit tests: no broker. */
class HarnessSignInResultsTest {

    @Test
    void progressSurvivesAWireRoundTrip() throws Exception {
        HarnessSignInResult.Progress sent =
                new HarnessSignInResult.Progress("TEST-1", HarnessSignInResult.Progress.SEAL_RUNNING, Instant.EPOCH);
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        byte[] bytes = mapper.writerFor(HarnessSignInResult.class).writeValueAsBytes(sent);

        assertTrue(new String(bytes, java.nio.charset.StandardCharsets.UTF_8).contains("\"type\":\"Progress\""));
        // The Kafka deserializer is not used here: outside Quarkus its mapper has no java.time module.
        assertEquals(sent, mapper.readValue(bytes, HarnessSignInResult.class));
    }

    @Test
    void nullPayloadIsAckedWithoutThrowing() throws Exception {
        AtomicBoolean acked = new AtomicBoolean();
        Message<HarnessSignInResult> empty = Message.of((HarnessSignInResult) null, () -> {
            acked.set(true);
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        });

        new HarnessSignInResults().onResult(empty).toCompletableFuture().get();

        assertTrue(acked.get(), "a record with no payload is acked, not left to be redelivered");
    }

    @Test
    void progressOrderListsEveryStepOnce() {
        assertEquals(8, HarnessSignInResult.Progress.ORDER.size());
        assertEquals(8, java.util.Set.copyOf(HarnessSignInResult.Progress.ORDER).size());
    }
}
