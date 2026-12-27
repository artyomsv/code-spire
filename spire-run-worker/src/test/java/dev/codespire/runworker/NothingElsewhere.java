package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import org.eclipse.microprofile.reactive.messaging.Message;

/** For a worker with no database: every build is on its host. {@link HeldElsewhereTest} has the real one. */
final class NothingElsewhere extends HeldElsewhere {

    @Override
    boolean isGivenBack(Message<RunCommand> message, RunCommand command) {
        return false;
    }

    @Override
    boolean isKnownElsewhere(String runId) {
        return false;
    }

    @Override
    boolean isLeftToItsHost(RunCommand.PublishWorkRun request) {
        return false;
    }
}
