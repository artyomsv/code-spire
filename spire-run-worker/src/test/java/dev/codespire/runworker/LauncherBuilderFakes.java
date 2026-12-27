package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.harness.HarnessInvocation;
import dev.codespire.runtime.RunUnitSpec;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** A builder that hands the launcher a unit the test made, for the tests of what the launcher does with one. */
final class LauncherBuilderFakes {

    private LauncherBuilderFakes() {
    }

    /** The launcher's builder answering every kind of unit with the given one, whose harness named no model call. */
    static void building(RunLauncher launcher, RunUnitSpec unit) {
        building(launcher, unit, Set.of());
    }

    /** The same, with the model call paths the builder took from the harness's route. */
    static void building(RunLauncher launcher, RunUnitSpec unit, Set<String> modelCallPaths) {
        RunUnitBuilder builder = new RunUnitBuilder() {
            @Override
            BuiltUnit builtRun(RunCommand.ExecuteRun command, HarnessAdapter adapter) {
                return new BuiltUnit(unit, modelCallPaths);
            }

            @Override
            BuiltUnit builtReview(RunCommand.ExecuteReviewRun review, HarnessAdapter adapter) {
                return new BuiltUnit(unit, modelCallPaths);
            }

            /** Says yes for a fork, so what refuses one here is the check on the unit these fakes built. */
            @Override
            Optional<AgentCredential> proxiedCredential(RunCommand.ExecuteRun command,
                    HarnessAdapter adapter, UnitTopology topology) {
                return Optional.of(AgentCredential.direct(anInvocation()));
            }
        };
        launcher.builder = builder;
    }

    static HarnessInvocation anInvocation() {
        return new HarnessInvocation("TEST-run", "TEST prompt", "/workspace", "TEST-model",
                Map.of(), Duration.ofSeconds(60));
    }
}
