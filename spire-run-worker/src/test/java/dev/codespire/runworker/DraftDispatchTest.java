package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkDraftBinding;
import dev.codespire.runworker.RunDispatcherTest.Delivery;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A specification or plan run on the build lane: claimed once, launched read-only, never held. */
class DraftDispatchTest {

    private static final UUID DRAFT_ATTEMPT = UUID.fromString("00000000-0000-4000-8000-000000000004");

    static final RunCommand.ExecuteWorkDraftRun DRAFT = new RunCommand.ExecuteWorkDraftRun(
            "run::github:acme/app:TEST-draft:1",
            new RunCommand.ExecuteRun("run::github:acme/app:TEST-draft:1", new RepoRef("acme", "app"),
                    "https://forge.example.test/acme/app.git", "main", "b".repeat(40), "spire/draft-" + DRAFT_ATTEMPT,
                    "TEST-write the specification", "codex", "gpt-5.6", "img", List.of(), 60, "enc-scm", "enc-harness"),
            new WorkDraftBinding("TEST-item", 1, DRAFT_ATTEMPT,
                    WorkDraftBinding.Kind.SPEC, "d".repeat(64)));

    private final DispatcherFixture fixture = new DispatcherFixture();

    /** A specification or plan run (M4 slice 3) takes the execute claim like any run, and launches read-only. */
    @Test
    void aDraftRunIsClaimedOnceAndLaunchedReadOnly() {
        fixture.dispatcher.onCommand(new Delivery(fixture.order).of(DRAFT)).toCompletableFuture().join();
        Delivery again = new Delivery(fixture.order);
        fixture.dispatcher.onCommand(again.of(DRAFT)).toCompletableFuture().join();

        assertEquals(1, fixture.launcher.readOnlyLaunches, "a redelivered draft must not spend twice");
        assertEquals(0, fixture.launcher.launches, "a draft run must never take the pushing path");
        assertTrue(again.acked);
        assertEquals(List.of("RunStarted", "RunWorkArtifact"),
                fixture.results.sent.stream().map(r -> r.getClass().getSimpleName()).toList());
        assertTrue(fixture.leases.released, "its unit is gone, so its lease is released");
    }

    /**
     * The held store is what {@code WorkRunWorker.recover} reads (A1): a draft run must never be put there, or
     * recovery would treat a destroyed read-only unit as a build awaiting publication.
     */
    @Test
    void recoverNeverSeesADraftRun() {
        int[] heldExecutions = {0};
        fixture.dispatcher.workRuns = new WorkRunWorker() {
            @Override
            public CompletionStage<Void> execute(Message<RunCommand> message, RunCommand.ExecuteWorkRun command) {
                heldExecutions[0]++;
                return CompletableFuture.completedFuture(null);
            }
        };

        fixture.dispatcher.onCommand(new Delivery(fixture.order).of(DRAFT)).toCompletableFuture().join();

        assertEquals(0, heldExecutions[0]);
        assertEquals(1, fixture.launcher.readOnlyLaunches);
    }
}
