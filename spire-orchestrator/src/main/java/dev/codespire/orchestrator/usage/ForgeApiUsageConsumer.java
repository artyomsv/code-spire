package dev.codespire.orchestrator.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

import java.util.concurrent.CompletionStage;

/** Stores every instance's forge API usage, this orchestrator's own included. */
@ApplicationScoped
public class ForgeApiUsageConsumer {

    private static final Logger LOG = Logger.getLogger(ForgeApiUsageConsumer.class);

    @Inject
    ForgeApiUsageStore store;

    /**
     * Always acknowledges. Fail-open on purpose: a summary that cannot be stored costs one window of counts, and the
     * next message brings the account's limits again. Dead-lettering it would not help, because the DLQ replays by a
     * type discriminator this message does not have. A record the deserializer dropped arrives as a null payload.
     */
    @Incoming("forge-api-usage-in")
    @Blocking
    public CompletionStage<Void> onUsage(Message<ForgeApiUsageReported> record) {
        keep(record.getPayload());
        return record.ack();
    }

    void keep(ForgeApiUsageReported message) {
        if (message == null || message.instanceId() == null || message.windowStart() == null) {
            return;
        }
        try {
            store.store(message);
        } catch (RuntimeException unstored) {
            LOG.warnf(unstored, "Forge API usage of %s was not stored; its window is lost", message.instanceId());
        }
    }
}
