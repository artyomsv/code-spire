package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.secrets.SecretScrub;
import java.util.List;

/**
 * Failures for worker decisions that decrypt nothing. Every method the held path reaches is answered here: the parent's
 * credentials are not injected, and a throw while the log filter takes a scrub would be swallowed there, unseen.
 */
class FakeRunFailures extends RunFailures {
    @Override public RunResult.RunFailed of(RunCommand.ExecuteRun execution, String cause, String detail) {
        return new RunResult.RunFailed(execution.runId(), cause, detail, false, null, List.of());
    }

    @Override public RunResult.RunFailed ofPublication(RunCommand.ExecuteRun execution, RunCommand.PublishWorkRun publication,
            String cause, String detail) {
        return of(execution, cause, detail);
    }

    @Override SecretScrub scrubFor(RunCommand.ExecuteRun execution) {
        return SecretScrub.of(List.of(new SecretScrub.Credential(null, "TEST-held-secret-0123456789")));
    }

    @Override SecretScrub scrubForPublication(RunCommand.ExecuteRun execution, RunCommand.PublishWorkRun publication) {
        return scrubFor(execution);
    }
}
