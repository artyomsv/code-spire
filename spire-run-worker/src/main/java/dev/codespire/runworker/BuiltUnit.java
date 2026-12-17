package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunUnitSpec;

import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * A run unit as {@link RunUnitBuilder} made it, and the routes whose 401 is its harness's credential refused
 * ({@link AgentCredential#modelCallPaths}). The paths stay with the launcher for the run and never ride on the unit:
 * no arm needs a harness's paths.
 *
 * @param unit           the unit the runtime creates
 * @param modelCallPaths empty when the agent holds the credential
 * @param harnessHosts   the harness's hosts when one proxy serves them and the repository's internet setting alike, else null
 */
record BuiltUnit(RunUnitSpec unit, Set<String> modelCallPaths, Set<String> harnessHosts) {

    BuiltUnit {
        modelCallPaths = Set.copyOf(modelCallPaths);
        harnessHosts = harnessHosts == null ? null : Set.copyOf(harnessHosts);
    }

    BuiltUnit(RunUnitSpec unit, Set<String> modelCallPaths) {
        this(unit, modelCallPaths, null);
    }

    /** The unit's record, where a host the harness does not declare was opened, or refused, by the setting. */
    SidecarRecords sourced(SidecarRecords seen) {
        if (harnessHosts == null) {
            return seen;
        }
        return new SidecarRecords(seen.egress().stream().map(attempt -> harnessHosts.contains(attempt.host()) ? attempt
                : new RunResult.EgressAttempt(attempt.host(), attempt.port(), attempt.allowed(), attempt.unreached(),
                        RunResult.EgressAttempt.WEB)).toList(), seen.modelProxy());
    }

    /** A unit with no model proxy: a fake builder's, or a unit whose agent holds the credential. */
    static BuiltUnit direct(RunUnitSpec unit) {
        return new BuiltUnit(unit, Set.of());
    }

    /** The same paths on the unit {@code shape} makes of this one. */
    BuiltUnit shaped(UnaryOperator<RunUnitSpec> shape) {
        return new BuiltUnit(shape.apply(unit), modelCallPaths, harnessHosts);
    }
}
