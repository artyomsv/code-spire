package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;

/**
 * The commands that hold a slot of the pool {@code build-runs} now. {@link RunWorkerStatusReporter} tells them to the
 * orchestrator, which counts each one against this worker and no other.
 *
 * <p>Not {@link WorkInHand}: that has reviews, sign-ins and publications too, which take no such slot.
 */
@ApplicationScoped
public class BuildLaneWork {

    private final ActiveWork<String> working = new ActiveWork<>();

    void enter(RunCommand command) {
        working.enter(idOf(command));
    }

    void leave(RunCommand command) {
        working.leave(idOf(command));
    }

    List<String> ids() {
        return working.names().stream().sorted().toList();
    }

    /** The id the orchestrator knows the slot by: a check has the run id of the build it checks, so its attempt is named. */
    private static String idOf(RunCommand command) {
        return command instanceof RunCommand.VerifyWork check ? check.attemptId().toString() : command.runId();
    }
}
