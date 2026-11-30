package dev.codespire.runworker;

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
 */
record BuiltUnit(RunUnitSpec unit, Set<String> modelCallPaths) {

    BuiltUnit {
        modelCallPaths = Set.copyOf(modelCallPaths);
    }

    /** A unit with no model proxy: a fake builder's, or a unit whose agent holds the credential. */
    static BuiltUnit direct(RunUnitSpec unit) {
        return new BuiltUnit(unit, Set.of());
    }

    /** The same paths on the unit {@code shape} makes of this one. */
    BuiltUnit shaped(UnaryOperator<RunUnitSpec> shape) {
        return new BuiltUnit(shape.apply(unit), modelCallPaths);
    }
}
