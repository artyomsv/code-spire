package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/** A build that waits for its permit, and two workers that both read it. */
abstract class TwoWorkersPublicationCase extends TwoWorkersCase {

    /** The owner of the build's lease, at each call of the arm for its publisher. */
    final List<String> owners = new CopyOnWriteArrayList<>();

    RunCommand.ExecuteWorkRun waiting() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.acknowledged(HeldBuildFixture.ready(held)); // Long ago, or nobody would have given a permit for it.
        fixture.runtime.duringPublication = () -> owners.add(leases.find(held.runId()).orElseThrow().ownerId());
        return held;
    }

    static RunControlListener controlOf(HeldBuildFixture worker) {
        RunControlListener listener = new RunControlListener();
        listener.hand = worker.builds.hand;
        listener.workRuns = worker.builds;
        return listener;
    }

    static RunRegistry stopsJustBeforeTheArmIsAsked() {
        return new RunRegistry() {
            @Override
            boolean unlessStopping(Runnable step) {
                stop();
                return super.unlessStopping(step);
            }
        };
    }

    /** The first worker drained and said so. */
    void isDrained() {
        fixture.builds.hand.drain();
        assertTrue(fixture.builds.hand.whenEmpty(() -> true));
    }

    List<RunResult> reportedOf(RunCommand.ExecuteWorkRun held) {
        return Stream.concat(fixture.reported.stream(), other.worker.reported.stream())
                .filter(result -> result.runId().equals(held.runId())).toList();
    }

    /** What the orchestrator hears of a permit that went back. */
    static RunWorkStoreUnavailable returned(RunCommand.PublishWorkRun permit) {
        return new RunWorkStoreUnavailable(permit.runId(), permit.permit().deliveryAttemptId(), permit.permit().issuedAt(),
                RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
    }
}
