package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.ShutdownEvent;
import jakarta.annotation.Priority;
import org.junit.jupiter.api.Test;

/** A stop takes no more runs before it makes its first slow call. */
class StopAdmissionTest {

    @Test
    void theFirstStepOfAStopClosesBothRunLanes() {
        ReadOnlyRunShutdown shutdown = new ReadOnlyRunShutdown();
        shutdown.registry = new RunRegistry();

        shutdown.takeNoMore(null);

        assertTrue(shutdown.registry.isStopping());
    }

    @Test
    void itComesBeforeTheSignInsAndTheLastStatus() throws NoSuchMethodException {
        int first = priorityOf(ReadOnlyRunShutdown.class, "takeNoMore");

        assertTrue(first < priorityOf(HarnessSignInWorker.class, "stop"));
        assertTrue(first < priorityOf(RunWorkerStatusReporter.class, "stopping"));
    }

    private static int priorityOf(Class<?> bean, String observer) throws NoSuchMethodException {
        return bean.getDeclaredMethod(observer, ShutdownEvent.class).getParameters()[0].getAnnotation(Priority.class)
                .value();
    }
}
