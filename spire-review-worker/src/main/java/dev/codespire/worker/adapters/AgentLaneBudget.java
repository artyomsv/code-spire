package dev.codespire.worker.adapters;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The agent lane's ack budget (review agents, increment 2), beside {@link LlmTimeoutBudget}, which covers
 * {@code commands-in}. The lane reads one record per poll with no prefetch and acks it once its claim row is written,
 * so a record waits at most for one call to free a pool thread and then for its own claim: the threshold must exceed
 * one call ({@code timeout × attempts}) plus the fetches before the claim. Refused at startup, for
 * {@link LlmTimeoutBudget}'s reason: a channel failed by an aged record stalls silently.
 */
@ApplicationScoped
public class AgentLaneBudget {

    /** The incoming channel this budget guards. */
    static final String CHANNEL = "agent-reviews-in";

    @ConfigProperty(name = "spire.llm.timeout-seconds", defaultValue = dev.codespire.llm.LlmConfig.DEFAULT_TIMEOUT_SECONDS)
    int timeoutSeconds;

    @ConfigProperty(name = "mp.messaging.incoming.agent-reviews-in.throttled.unprocessed-record-max-age.ms",
            defaultValue = "60000")
    int ackMaxAgeMs;

    void enforceAckHeadroom(@Observes StartupEvent event) {
        String refusal = refusalFor(timeoutSeconds, ackMaxAgeMs);
        if (refusal != null) {
            throw new IllegalStateException(refusal);
        }
    }

    /** What one agent record may wait between being polled and being acknowledged. */
    static long needed(int timeoutSeconds) {
        return (long) timeoutSeconds * 1000L * LlmTimeoutBudget.ATTEMPTS_PER_CALL + LlmTimeoutBudget.NON_LLM_OVERHEAD_MS;
    }

    /** Null when the pairing is safe; else the reason, naming the setting to change. Pure, for the test. */
    static String refusalFor(int timeoutSeconds, int ackMaxAgeMs) {
        if (timeoutSeconds <= 0 || ackMaxAgeMs <= 0) {
            return "mp.messaging.incoming." + CHANNEL + ": spire.llm.timeout-seconds (" + timeoutSeconds
                    + ") and the ack threshold (" + ackMaxAgeMs + "ms) must both be positive.";
        }
        long needed = needed(timeoutSeconds);
        if (ackMaxAgeMs > needed) {
            return null;
        }
        return "mp.messaging.incoming." + CHANNEL + ".throttled.unprocessed-record-max-age.ms is " + ackMaxAgeMs
                + "ms, which does not exceed the " + needed + "ms an agent record may wait for a thread (one model call "
                + "at spire.llm.timeout-seconds=" + timeoutSeconds + ") and its claim. Raise SPIRE_KAFKA_ACK_MAX_AGE_MS "
                + "above " + needed + " or lower the LLM timeout.";
    }
}
