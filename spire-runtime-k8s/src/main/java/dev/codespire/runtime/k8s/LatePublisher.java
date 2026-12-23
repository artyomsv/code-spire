package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunUnitSpec;
import java.util.List;

/**
 * The publisher pods that run after a unit's agent has ended. Each is a pod of its own, with the write credential, and
 * none exists while the agent runs.
 */
enum LatePublisher {
    /** Pod B of a run that pushes: it gates the handoff and pushes it. */
    PUSH("-publish", UnitPolicies.PUBLISHER_ROLE, List.of(PublisherPod.AGENT_ENDED)),
    /** Pod G of a held build: it gates the handoff, prints the checkpoint and pushes nothing. */
    GATE("-gate", UnitPolicies.GATE_ROLE, List.of(PublisherPod.AGENT_ENDED)),
    /** Pod B of a held build with a permit: the unit was parked, and this pod pushes the permitted head. */
    PERMITTED("-publish", UnitPolicies.PUBLISHER_ROLE, List.of()),
    OBSERVE("-observe", UnitPolicies.PUBLISHER_ROLE, List.of());

    private final String suffix;
    private final String role;
    private final List<String> arguments;

    LatePublisher(String suffix, String role, List<String> arguments) {
        this.suffix = suffix;
        this.role = role;
        this.arguments = arguments;
    }

    /** Which publisher follows this unit's agent: the gate of a held build, else the one that pushes. */
    static LatePublisher after(RunUnitSpec spec) {
        return UnitRefusals.isHeld(spec) ? GATE : PUSH;
    }

    String podName(String runId) {
        return UnitNames.anchor(runId) + suffix;
    }

    String policyName(String runId) {
        return podName(runId) + "-policy";
    }

    /** The role label: the policy that opens a way to the forge selects it, and no other pod of the unit carries it. */
    String role() {
        return role;
    }

    /** What is added to the publisher's own command. */
    List<String> arguments() {
        return arguments;
    }
}
