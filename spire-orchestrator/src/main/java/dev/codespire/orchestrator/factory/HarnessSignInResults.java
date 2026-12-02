package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.HarnessSignInResult;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

/**
 * What the trusted sign-in unit reported, applied to the sign-in a person is watching (M3.5 part F).
 *
 * <p>A thin saga on purpose: every decision is in {@link HarnessSignIns}, where it is reachable from a
 * test without a broker. This class exists to take a record off a topic and hand it over.
 */
@ApplicationScoped
public class HarnessSignInResults {

    private static final Logger LOG = Logger.getLogger(HarnessSignInResults.class);

    @Inject HarnessSignIns signIns;

    @Incoming("harness-sign-in-results-in")
    @Blocking(ordered = false)
    public java.util.concurrent.CompletionStage<Void> onResult(Message<HarnessSignInResult> message) {
        HarnessSignInResult result = message.getPayload();
        if (result == null) {
            // The deserializer answers null for a record it could not read, and has logged why. Acking
            // keeps the channel alive; throwing here would redeliver the same nothing for ever.
            LOG.warn("a sign-in result with no payload was dropped");
            return message.ack();
        }
        try {
            switch (result) {
                case HarnessSignInResult.Prompted prompted -> signIns.prompted(prompted);
                case HarnessSignInResult.Completed completed -> signIns.completed(completed);
                case HarnessSignInResult.Failed failed -> signIns.failed(failed);
                case HarnessSignInResult.Progress progress -> signIns.progress(progress);
            }
        } catch (RuntimeException failure) {
            // NACK, not ack. Acknowledging a result this could not store threw away the only copy of a
            // credential the operator had just approved, left the row open for ever, and hid the fault
            // from the dead-letter queue this channel declares. Nacking keeps it reachable.
            LOG.errorf(failure, "sign-in %s could not be recorded", result.signInId());
            return message.nack(failure);
        }
        return message.ack();
    }
}
