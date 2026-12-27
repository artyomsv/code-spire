package dev.codespire.runworker;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;

/**
 * The launcher's two long waits for the runtime: for the unit to exist, and for its agent to end. A worker that stops
 * interrupts them, and what they answer or throw then is the stop's doing and not the run's ({@link WorkerStopped}).
 */
record UnitWaits(RunRuntime runtime, RunLauncher.Launch launch) {

    /** The unit, held when it is a held build's. Not begun once the worker stops: nobody would read its agent. */
    RunHandle created(RunUnitSpec unit) {
        WorkerStopped.check(launch.observer()::isAbandoned);
        return WorkerStopped.after(launch.observer()::isAbandoned, () -> create(unit));
    }

    private RunHandle create(RunUnitSpec unit) {
        if (launch.work() == null) {
            return runtime.create(unit);
        }
        return ((PublicationRuntime) runtime).createHeld(unit, new PublicationKey(launch.work().work().publicationKey()));
    }

    Finalization salvaged(RunHandle handle) {
        return WorkerStopped.after(launch.observer()::isAbandoned, () -> runtime.salvage(handle));
    }
}
