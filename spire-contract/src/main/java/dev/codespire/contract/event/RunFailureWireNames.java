package dev.codespire.contract.event;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Every name a failure cause arrives under, and the cause it means. */
final class RunFailureWireNames {

    /**
     * Every alias that maps onto a value, from the vocabularies that reach the wire.
     *
     * <p>The harness names a failure in its own terms and the publisher in its own; both are older
     * than this set and neither should be forced to adopt it, because each is meaningful inside its
     * own module. The translation belongs here, where the wire vocabulary is defined.
     */
    private static final Map<String, RunFailureCause> ALIASES = Map.ofEntries(
            // spire-harness FailureCause: the agent's own words for "ran, did not deliver".
            Map.entry("PROVIDER_ERROR", RunFailureCause.MODEL_UNAVAILABLE),
            Map.entry("NO_MODEL_RESPONSE", RunFailureCause.MODEL_UNAVAILABLE),
            Map.entry("HARNESS_EXIT_NONZERO", RunFailureCause.AGENT_FAILED),
            Map.entry("TIMED_OUT", RunFailureCause.AGENT_TIMEOUT),
            Map.entry("OUT_OF_MEMORY", RunFailureCause.SANDBOX_LOST),
            Map.entry("EVICTED", RunFailureCause.SANDBOX_LOST),
            Map.entry("SANDBOX_UNREACHABLE", RunFailureCause.SANDBOX_LOST),
            Map.entry("PUSH_GATE_REFUSED", RunFailureCause.GATE_REFUSED),
            // spire-publisher outcome JSON.
            // Held publication failed its authority/head gate after the build already ran.
            // Repeating the same permit cannot repair either refusal; measured usage still counts.
            Map.entry("PUBLICATION_PERMIT_EXPIRED", RunFailureCause.GATE_REFUSED),
            Map.entry("PERMITTED_HEAD_UNAVAILABLE", RunFailureCause.GATE_REFUSED),
            // M4 land fix: the item branch moved after approval, read before the push; a stale parent by name.
            Map.entry("REMOTE_HEAD_MOVED", RunFailureCause.NON_FAST_FORWARD),
            // M4 land fix: the permit's merged base tip cannot excuse the base's paths, so the gate cannot pass it.
            Map.entry("BASE_TIP_UNAVAILABLE", RunFailureCause.GATE_REFUSED),
            // The agent left conflict marks of the init's base merge, so the gate published nothing.
            Map.entry("MERGE_UNRESOLVED", RunFailureCause.GATE_REFUSED),
            Map.entry("PUSH_FAILED", RunFailureCause.PUSH_TRANSPORT_FAILED),
            Map.entry("REFUSAL_UNRESOLVED", RunFailureCause.PUSH_REJECTED),
            Map.entry("MOVEMENT_UNRESOLVED", RunFailureCause.NON_FAST_FORWARD),
            Map.entry("TRANSPORT_UNRESOLVED", RunFailureCause.PUSH_TRANSPORT_FAILED),
            Map.entry("REMOTE_HEAD_UNCHANGED", RunFailureCause.WORKER_FAILED),
            Map.entry("HANDOFF_LOST", RunFailureCause.CHECKPOINT_MISSING),
            Map.entry("PUBLISHER_FAILED", RunFailureCause.WORKER_FAILED),
            Map.entry("VERIFY_PREPARE_FAILED", RunFailureCause.CLONE_FAILED));

    /**
     * Canonical names and aliases in one lookup.
     *
     * <p>{@code toUnmodifiableMap} throws on a duplicate key, so an alias that shadows a canonical
     * name fails at class initialisation rather than quietly winning at runtime.
     */
    private static final Map<String, RunFailureCause> BY_WIRE_VALUE = Stream.concat(
                    Stream.of(RunFailureCause.values()).map(cause -> Map.entry(cause.name(), cause)),
                    ALIASES.entrySet().stream())
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

    private RunFailureWireNames() {
    }

    /** The cause that a non-blank wire value names, or empty when this version does not know it. */
    static Optional<RunFailureCause> causeOf(String wireValue) {
        return Optional.ofNullable(BY_WIRE_VALUE.get(wireValue.strip().toUpperCase(Locale.ROOT)));
    }
}
