package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

/** What the orchestrator hears of a command while it holds a slot of the build lane (artyomsv/code-spire#679). */
class BuildLaneStatusTest {

    private final DispatcherFixture fixture = new DispatcherFixture();

    private void handles(RunCommand command) {
        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(command)).toCompletableFuture().join();
    }

    private void checksDo(Supplier<CompletionStage<Void>> work) {
        fixture.dispatcher.verifies = new WorkVerifyWorker() {
            @Override
            public CompletionStage<Void> execute(Message<RunCommand> message, RunCommand.VerifyWork command) {
                return work.get();
            }
        };
    }

    @Test
    void aRunIsListedBeforeItsClaimAndUntilItsResultIsOut() {
        handles(DraftDispatchTest.DRAFT);

        assertEquals(List.of(List.of(DraftDispatchTest.DRAFT.runId()), List.of()), fixture.listed);
        assertEquals(List.of(), fixture.doneBeforeEach.getFirst(), "a claimed run that nobody lists counts nowhere");
        assertEquals(fixture.order, fixture.doneBeforeEach.getLast(), "it left the list before its work was done");
        assertTrue(fixture.order.contains("launch-read-only"), "guards the guard: " + fixture.order);
    }

    /** Its run id is the build's, which may be listed by another worker. */
    @Test
    void aCheckIsListedUnderItsAttempt() {
        checksDo(() -> RunExecution.DONE);
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(HeldRunLauncherTest.COMMAND);

        handles(check);

        assertEquals(List.of(List.of(check.attemptId().toString()), List.of()), fixture.listed);
    }

    /** Else the worker would say for ever that the slot is taken. */
    @Test
    void aHandlerThatThrowsGivesTheSlotBack() {
        checksDo(() -> {
            throw new IllegalStateException("TEST");
        });

        assertThrows(IllegalStateException.class, () -> handles(HeldBuildFixture.checkOf(HeldRunLauncherTest.COMMAND)));

        assertEquals(List.of(), fixture.listed.getLast());
        assertEquals(2, fixture.listed.size());
    }

    @Test
    void aCommandThatADrainRefusesIsNotListed() {
        fixture.dispatcher.hand.drain();

        handles(DraftDispatchTest.DRAFT);

        assertEquals(List.of(), fixture.listed);
    }
}
