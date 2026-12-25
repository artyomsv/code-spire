package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import io.smallrye.reactive.messaging.kafka.Record;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;

/**
 * What a run says of its cancel. The line is written once: a cancel that comes while the unit is made has two readers, and the
 * orchestrator sends the same cancel again while the run goes on.
 */
class CancelNoteTest {

    private static final String RUN = ReviewRunDispatcherTest.REVIEW.runId();

    private final RunDispatcherTest.FakeClaims claims = new RunDispatcherTest.FakeClaims(new ArrayList<>());

    private final RunRegistry registry = new RunRegistry();

    private final List<String> notes = new ArrayList<>();

    @Test
    void theSameCancelAgainWritesNoSecondLine() {
        RunControlListener listener = new RunControlListener();
        listener.hand = new WorkInHand();
        listener.runtime = new RunControlListenerTest.FakeRuntime();
        listener.registry = registry;
        listener.claims = new RunControlListenerTest.FakeClaims();
        registry.register(RUN, "codex", new RunHandle(RUN, "TEST-unit"), (kind, text, error) -> notes.add(kind));

        listener.onControl(new RunCommand.CancelRun(RUN, "TEST-reason"));
        listener.onControl(new RunCommand.CancelRun(RUN, "TEST-reason"));

        assertEquals(List.of("CANCELLED"), notes);
    }

    /** Whether it may have spent, for the caps of {@code /fix}. */
    @Test
    void onlyACancelBeforeTheStartSaysSo() {
        DispatcherFixture late = new DispatcherFixture();
        late.launcher.result = new RunResult.RunFailed(RunDispatcherTest.EXECUTE.runId(), "AGENT_FAILED", "TEST exit 137", false,
                null, List.of());
        late.launcher.onLaunch = () -> late.registry.cancel(RunDispatcherTest.EXECUTE.runId());
        DispatcherFixture early = new DispatcherFixture();
        early.claims.taken.add(RunDispatcherTest.EXECUTE.runId() + "/" + RunDispatcher.CANCEL_SLOT);

        assertFalse(RunFailureFacts.orNone(factsOf(late)).saysBeforeStart());
        assertEquals(RunFailureFacts.BEFORE_START, factsOf(early));
    }

    private static RunFailureFacts factsOf(DispatcherFixture fixture) {
        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(RunDispatcherTest.EXECUTE))
                .toCompletableFuture().join();
        return ((RunResult.RunFailed) fixture.results.sent.getLast()).facts();
    }

    private void unitIsMade(RunDispatcherTest.FakeEmitter broker) {
        claims.taken.add(RUN + "/" + RunDispatcher.CANCEL_SLOT);
        RunLane lane = new RunLane(claims, new RunDispatcherTest.FakeRuntime(), new RunDispatcherTest.FakeLeases(new ArrayList<>()),
                registry, RunLauncherTest.failuresWith(null), broker, null, 1, null);
        new RunLeaseKeeper(lane, new LaneResults(broker, 1), ReviewRunDispatcherTest.REVIEW.execution())
                .unitCreated("TEST-unit", (kind, text, error) -> notes.add(kind));
    }

    @Test
    void theClaimThatWasReadFirstWritesIt() {
        unitIsMade(new RunDispatcherTest.FakeEmitter());

        assertEquals(List.of(RunDispatcher.CANCELLED_NOTE), notes);
        assertTrue(registry.cancel(RUN).orElseThrow().cancelled(), "or the message that follows writes it again");
    }

    /** The message is read once the run can be found, and that is before its claim is read. */
    @Test
    void aMessageThatWasReadFirstLeavesNothingToWrite() {
        unitIsMade(new RunDispatcherTest.FakeEmitter() {
            @Override
            public CompletionStage<Void> send(Record<String, RunResult> start) {
                registry.cancel(RUN); // As the control listener does, which writes the line itself.
                return super.send(start);
            }
        });

        assertEquals(List.of(), notes);
        assertTrue(registry.wasCancelled(RUN));
    }
}
