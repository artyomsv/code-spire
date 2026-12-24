package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunTarget;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The tests of the queue replace this transport, so what it hands on is tested here. */
class WorkPrepareTransportTest {

    @Test
    void aDraftGoesToTheWorkerThatItsClaimChose() {
        List<RunTarget> targets = new ArrayList<>();
        WorkPrepareTransport transport = new WorkPrepareTransport();
        transport.launch = new RunLaunch() {
            @Override
            public Outcome launch(RunCommand.ExecuteWorkDraftRun command, RunTarget target) {
                targets.add(target);
                return new Dispatched();
            }
        };
        RunTarget chosen = new RunTarget("TEST-worker", 3);

        transport.dispatch(null, chosen);

        assertEquals(List.of(chosen), targets);
    }
}
