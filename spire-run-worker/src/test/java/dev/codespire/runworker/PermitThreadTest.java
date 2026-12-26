package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

/**
 * A permit runs on a thread of its own (artyomsv/code-spire#679), and is in this worker's hand from its arrival until its
 * end. {@link PermitsOnTheControlChannelTest} has the real channel.
 */
@QuarkusTest
class PermitThreadTest extends PermitCase {

    @Inject
    HeldObjects objects;

    private final List<Runnable> begun = new ArrayList<>();

    private final AtomicInteger acks = new AtomicInteger();

    private void arrives(RunCommand command) {
        RunControlListener listener = controlOf(fixture);
        listener.permits = begun::add;
        listener.onMessage(Message.<RunCommand>of(command, () -> {
            acks.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        })).toCompletableFuture().join();
    }

    private void arrivesWithoutAThread() {
        RunControlListener listener = controlOf(fixture);
        listener.permits = task -> {
            throw new OutOfMemoryError("TEST no thread");
        };
        AtomicInteger nacks = new AtomicInteger();
        Supplier<CompletionStage<Void>> ack = () -> {
            throw new AssertionError("acked");
        };
        Function<Throwable, CompletionStage<Void>> nack = failure -> {
            nacks.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        };
        listener.onMessage(Message.<RunCommand>of(permit, ack, nack)).toCompletableFuture().join();
        assertEquals(1, nacks.get());
    }

    private void assertNoStopWaits() {
        stops();

        fixture.builds.awaitHandBacks(null);

        assertTrue(fixture.builds.deadline.timeLeft().compareTo(Duration.ofSeconds(15)) > 0, "the stop waited");
    }

    /** Nothing would ever end it. */
    @Test
    void aPermitWithNoThreadIsNotInHand() {
        arrivesWithoutAThread();

        assertEquals(List.of(), fixture.builds.hand.names());
        assertNoStopWaits();
    }

    @Test
    void aPermitOfADrainedWorkerWithNoThreadHoldsNoStop() {
        isDrained();

        arrivesWithoutAThread();

        assertNoStopWaits();
    }

    @Test
    void anUnsentAnswerOfARunWhosePermitHasNoThreadIsKept() {
        change("UPDATE runworker.work_run SET ready_sent_at=NULL WHERE run_id=?", held.runId());

        arrivesWithoutAThread();

        assertEquals(List.of(held.runId() + " (its answer is not sent)"), fixture.builds.hand.names());
    }

    private void assertAStopWaits() {
        fixture.builds.deadline.budget = Duration.ofMillis(300);
        stops();

        fixture.builds.awaitHandBacks(null);

        assertFalse(fixture.builds.deadline.timeLeft().isPositive(), "the stop did not wait");
    }

    @Test
    void aPermitIsInHandBeforeItsThreadBegins() {
        arrives(permit);

        assertEquals(List.of(held.runId()), fixture.builds.hand.names(), "a drain would end");
        assertAStopWaits();
    }

    @Test
    void aStopWaitsForAPermitOfADrainedWorkerBeforeItsThreadBegins() {
        isDrained();

        arrives(permit);

        assertAStopWaits();
    }

    /** An earlier ack would let the broker forget a permit that this worker still has. */
    @Test
    void theRecordIsAckedAtTheEndOfThePermit() {
        arrives(permit);
        assertEquals(0, acks.get());

        begun.getFirst().run();

        assertEquals(1, acks.get());
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertTrue(fixture.builds.hand.isEmpty());
    }

    /** Else the record is too old one day, and the channel ends for every cancel too. */
    @Test
    void aPermitThatFailsIsAckedToo() {
        fixture.builds.registry = new RunRegistry() {
            @Override
            public void forget(String runId) {
                super.forget(runId);
                throw new IllegalStateException("TEST after the publisher");
            }
        };
        arrives(permit);

        begun.getFirst().run();

        assertEquals(1, acks.get());
    }

    @Test
    void anotherCommandNeedsNoThreadAndIsAckedAtOnce() {
        arrives(new RunCommand.HoldWorkRun(held.runId(), held.work()));

        assertEquals(List.of(), begun);
        assertEquals(1, acks.get());
        assertTrue(runs.revoked(held));
    }

    /** The broker has the answer. A question to a database that is away now would keep it, and a drain would wait for it. */
    @Test
    void anAnswerThatWasSentIsNotAskedForAgain() {
        AtomicInteger asked = new AtomicInteger();
        WorkRunStore store = new WorkRunStore() {
            @Override
            boolean isUnsent(String runId) {
                if (asked.incrementAndGet() > 1) {
                    throw new IllegalStateException("TEST database away");
                }
                return super.isUnsent(runId);
            }
        };
        store.dataSource = dataSource;
        store.mapper = mapper;
        store.encryption = encryption;
        store.leases = leases;
        store.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);
        store.objects = objects;
        fixture.builds.store = store;

        controlOf(fixture).onControl(permit);

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertEquals(1, asked.get());
        assertEquals(List.of(), fixture.builds.hand.names());
    }
}
