package dev.codespire.runworker;

import io.quarkus.scheduler.Scheduled;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A scheduled method that reports through an emitter skips its ticks until the application runs, as the sign-in
 * heartbeat does (#469): a first tick at startup comes before the emitter can be injected and logs an ERROR. None of
 * these has a {@code delayed}, so nothing else holds that tick back.
 */
class ScheduledEmitterStartupTest {

    private static final Map<Class<?>, String> SENDERS = Map.of(
            OrphanWatchdog.class, "sweep",
            RunWorkerStatusReporter.class, "report",
            HeldUnderAnotherName.class, "sweep",
            WorkRunWorker.class, "recover",
            WorkVerifyWorker.class, "recover");

    @Test
    void everyScheduledSenderSkipsUntilTheApplicationRuns() throws NoSuchMethodException {
        for (Map.Entry<Class<?>, String> sender : SENDERS.entrySet()) {
            Scheduled scheduled = sender.getKey().getDeclaredMethod(sender.getValue()).getAnnotation(Scheduled.class);

            assertEquals(Scheduled.ApplicationNotRunning.class, scheduled.skipExecutionIf(),
                    sender.getKey().getSimpleName() + "#" + sender.getValue());
        }
    }
}
