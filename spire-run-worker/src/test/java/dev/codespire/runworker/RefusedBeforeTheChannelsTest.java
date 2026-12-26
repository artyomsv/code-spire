package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.interceptor.Interceptor;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A worker that a new limit refuses must not have read a command that the old worker could still take. */
class RefusedBeforeTheChannelsTest {

    @ParameterizedTest
    @ValueSource(classes = {HeartbeatLiveness.class, ReadOnlyRunShutdown.class, RunHost.class})
    void theRefusalComesBeforeTheChannelsStart(Class<?> check) throws NoSuchMethodException {
        Priority priority = check.getDeclaredMethod("check", StartupEvent.class).getParameters()[0]
                .getAnnotation(Priority.class);

        assertTrue(priority != null && priority.value() < Interceptor.Priority.LIBRARY_BEFORE);
    }
}
