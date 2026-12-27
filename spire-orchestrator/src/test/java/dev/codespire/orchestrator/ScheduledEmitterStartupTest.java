package dev.codespire.orchestrator;

import dev.codespire.orchestrator.pipeline.ReviewRetryScheduler;
import dev.codespire.orchestrator.buildstore.BuildStoreBroadcast;
import dev.codespire.orchestrator.work.WorkItemOutbox;
import dev.codespire.orchestrator.factory.RunCancels;
import dev.codespire.orchestrator.work.WorkRunHolds;
import io.quarkus.scheduler.Scheduled;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A scheduled method that sends on an emitter skips its ticks until the application runs.
 *
 * <p>{@code WorkItemOutbox#publish} ticked at startup before its emitter could be injected and logged "SRMSG00019 Unable
 * to connect an emitter with the channel work-events-out" (seen live 2026-12-02); the run worker's heartbeat had the
 * same defect (#469). These methods have no {@code delayed} either, so nothing else holds their first tick back.
 */
class ScheduledEmitterStartupTest {

    private static final Map<Class<?>, String> SENDERS = Map.of(
            BuildStoreBroadcast.class, "send",
            WorkItemOutbox.class, "publish",
            WorkRunHolds.class, "drain",
            RunCancels.class, "sweep",
            ReviewRetryScheduler.class, "dispatchDueRetries");

    @Test
    void everyScheduledSenderSkipsUntilTheApplicationRuns() throws NoSuchMethodException {
        for (Map.Entry<Class<?>, String> sender : SENDERS.entrySet()) {
            Scheduled scheduled = sender.getKey().getDeclaredMethod(sender.getValue()).getAnnotation(Scheduled.class);

            assertEquals(Scheduled.ApplicationNotRunning.class, scheduled.skipExecutionIf(),
                    sender.getKey().getSimpleName() + "#" + sender.getValue());
        }
    }
}
