package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.orchestrator.factory.RunCommandEmitter;
import dev.codespire.orchestrator.factory.RunTarget;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The tests of the queue replace this transport, so the way from it to the broker is tested here. */
class WorkVerifyTransportTest {

    @Test
    void aCheckGoesToTheWorkerThatItsClaimChose() {
        List<RunTarget> targets = new ArrayList<>();
        WorkVerifyTransport transport = new WorkVerifyTransport();
        transport.emitter = new RunCommandEmitter() {
            @Override
            public void dispatch(RunCommand command, RunTarget target) {
                targets.add(target);
            }
        };
        RunTarget chosen = new RunTarget("TEST-worker", 3);

        transport.dispatch(new RunCommand.VerifyWork("TEST-run", new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)),
                UUID.randomUUID(), "b".repeat(40), List.of("TEST-check"), 60), chosen);

        assertEquals(List.of(chosen), targets);
    }
}
