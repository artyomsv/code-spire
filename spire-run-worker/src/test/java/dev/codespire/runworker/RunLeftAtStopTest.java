package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import io.smallrye.reactive.messaging.kafka.Record;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A {@code /fix} whose publisher works beside its agent, when the worker stops: it is left as a kill would leave it. */
class RunLeftAtStopTest {

    private static final String RUN = RunDispatcherTest.EXECUTE.runId();

    private final DispatcherFixture fixture = new DispatcherFixture();

    @AfterEach
    void secrets() {
        LiveSecrets.forget(RUN);
    }

    private void dispatch() {
        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(RunDispatcherTest.EXECUTE))
                .toCompletableFuture().join();
    }

    private List<String> sent() {
        return fixture.results.sent.stream().map(result -> result.getClass().getSimpleName()).toList();
    }

    @Test
    void aFixThatEndsDuringTheStopIsLeftToTheNextWorker() {
        fixture.launcher.releasesTheUnit = false;
        fixture.launcher.onLaunch = fixture.registry::stop;

        dispatch();

        assertEquals(List.of("RunStarted"), sent());
        assertFalse(fixture.leases.released);
        assertFalse(fixture.leases.preserved, "its lease must age for the watchdog");
        assertTrue(fixture.registry.isExecuting(RUN));
        assertEquals(List.of(), fixture.runtime.cancelled);
    }

    /** The broker did not take its result and its unit is still there: the unit with an ageing lease reports the run. */
    @Test
    void aFixWhoseReportFailsDuringTheStopKeepsItsLease() {
        fixture.launcher.releasesTheUnit = false;
        fixture.dispatcher.results = new RunDispatcherTest.FakeEmitter() {
            @Override
            public java.util.concurrent.CompletionStage<Void> send(Record<String, RunResult> record) {
                if (!(record.value() instanceof RunResult.RunStarted)) {
                    fixture.registry.stop();
                    refuseAll = true;
                }
                return super.send(record);
            }
        };

        dispatch();

        assertFalse(fixture.leases.released);
        assertFalse(fixture.leases.preserved);
        assertTrue(fixture.registry.isExecuting(RUN));
    }

    /** Nothing names this run to the next worker, so the result that exists is said. */
    @Test
    void aFixWithNoUnitIsReportedDuringTheStop() {
        fixture.launcher.unitId = null;
        fixture.launcher.onLaunch = fixture.registry::stop;

        dispatch();

        assertEquals(List.of(fixture.launcher.result), fixture.results.sent);
    }

    @Test
    void aFixWhoseUnitWasRemovedIsReportedDuringTheStop() {
        fixture.launcher.onLaunch = fixture.registry::stop;

        dispatch();

        assertEquals(List.of("RunStarted", fixture.launcher.result.getClass().getSimpleName()), sent());
        assertTrue(fixture.leases.released);
    }

    /** The interrupt can reach a thread that waits for the broker: the broker refused nothing, so nothing says it did. */
    @Test
    void anInterruptedReportIsNotReplacedByAShorterOne() {
        List<RunResult> asked = new ArrayList<>();
        Emitter<Record<String, RunResult>> broker = new RunDispatcherTest.FakeEmitter() {
            @Override
            public java.util.concurrent.CompletionStage<Void> send(Record<String, RunResult> record) {
                asked.add(record.value());
                return new java.util.concurrent.CompletableFuture<>();
            }
        };
        Thread.currentThread().interrupt();
        try {
            assertFalse(new LaneResults(broker, 30).emit(fixture.launcher.result));
        } finally {
            assertTrue(Thread.interrupted(), "the interrupt is kept for the caller");
        }
        assertEquals(1, asked.size(), asked.toString());
    }
}
