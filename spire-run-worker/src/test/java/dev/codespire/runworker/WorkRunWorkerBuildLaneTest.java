package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunUnitSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

/**
 * M5: a runtime that serves review runs only refuses a held build with its detail, before any lease or unit. Every
 * collaborator method the refusal path reaches is answered here; an un-answered one would open a real database.
 */
class WorkRunWorkerBuildLaneTest {

    private final RunCommand.ExecuteWorkRun command = HeldRunLauncherTest.COMMAND;

    private final List<String> events = new ArrayList<>();

    private final List<RunResult> stored = new ArrayList<>();

    private int launches;

    private WorkRunWorker worker(ArmFakeRuntime runtime) {
        WorkRunWorker worker = new WorkRunWorker();
        worker.runtime = runtime;
        worker.registry = new RunRegistry();
        worker.store = new WorkRunStore() {
            @Override public boolean claim(RunCommand.ExecuteWorkRun execution) { return true; }
            @Override public boolean revoked(RunCommand.ExecuteWorkRun execution) { return false; }
            @Override public void buildResult(RunResult result) { stored.add(result); }
            @Override public List<RunResult> pendingResults() { return List.of(); }
        };
        worker.claims = new RunClaimStore() {
            @Override public boolean taken(String id, String slot) { return false; }
        };
        worker.leases = new WorkspaceLeases() {
            @Override public boolean take(String id) { events.add("take-lease"); return true; }
            @Override public void preserve(String id) { events.add("preserve"); }
        };
        worker.launcher = new RunLauncher() {
            @Override public RunResult launchHeld(RunCommand.ExecuteWorkRun execution, RunObserver observer,
                    Consumer<RunUnitSpec> saved) {
                launches++;
                throw new AssertionError("a refused build must not launch");
            }
        };
        worker.failures = new RunFailures() {
            @Override public RunResult.RunFailed of(RunCommand.ExecuteRun execution, String cause, String detail) {
                return new RunResult.RunFailed(execution.runId(), cause, detail, false, null, List.of());
            }
        };
        return worker;
    }

    @Test
    void aRuntimeThatServesReviewsOnlyRefusesAHeldBuildBeforeAnyLease() {
        ArmFakeRuntime runtime = new ArmFakeRuntime();
        runtime.buildLaneRefusal = Optional.of("TEST-refusal");

        worker(runtime).execute(Message.of((RunCommand) command, () -> CompletableFuture.completedFuture(null)),
                command).toCompletableFuture().join();

        assertEquals(0, launches);
        RunResult.RunFailed failure = assertInstanceOf(RunResult.RunFailed.class, stored.getFirst());
        assertEquals("BAD_COMMAND", failure.cause());
        assertEquals("TEST-refusal", failure.detail());
        assertFalse(events.contains("take-lease"), "no lease is taken: " + events);
    }
}
