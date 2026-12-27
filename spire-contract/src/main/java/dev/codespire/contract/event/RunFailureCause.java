package dev.codespire.contract.event;

import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Why a run failed, from a closed set, recorded as data (FR-F9).
 *
 * <p>"Read the logs" is not a failure cause, and neither is a free string. A cause used to arrive
 * from three vocabularies that agreed with each other only partly — three literals in the launcher,
 * the harness's own {@code FailureCause}, and whatever the publisher wrote into its outcome JSON —
 * and landed in an unconstrained {@code VARCHAR(32)}. A typo in any writer became a category no
 * query matched and no operator saw grouped.
 *
 * <p><b>Each value earns its place by being actionable by a different person, or actionable in a
 * different way.</b> That is the test for adding one, and it is why the harness's twelve values do
 * not map one-to-one. {@code PROVIDER_ERROR} and {@code NO_MODEL_RESPONSE} become
 * {@link #MODEL_UNAVAILABLE} while {@code HARNESS_EXIT_NONZERO} becomes {@link #AGENT_FAILED}, and
 * the split is load-bearing: an outage clears and deserves a retry, an agent that ran and failed the
 * task will fail it again. An earlier draft collapsed all three and a test caught it, because the
 * collapse quietly took the retry away from the one of them that had earned it.
 *
 * <p><b>Parsing is lenient although the set is closed, and the two are not in tension.</b> An
 * unrecognised value becomes {@link #UNCLASSIFIED} rather than throwing. The alternative has already
 * cost this project a paid run: a value the pipeline could not accept threw inside a result handler
 * and dead-lettered a review that had already been charged for. A failure to classify must never
 * become a second failure — least of all after the money is spent.
 */
public enum RunFailureCause {

    // --- The request was wrong. The person who asked fixes it. ---

    /** Malformed or unacceptable dispatch input. The same command fails the same way. */
    BAD_COMMAND(false, false, "The run could not be started as it was asked for"),

    // --- The deployment is misconfigured. An operator fixes configuration. ---

    /** The agent or publisher image could not be pulled. A registry blip is transient. */
    IMAGE_UNAVAILABLE(true, false, "An image of the run could not be pulled"),

    /** The publisher started without something it needs. Configuration, not weather. */
    PUBLISHER_MISCONFIGURED(false, true, "The publisher started without a setting it needs"),

    /** No runtime could place the unit — the daemon is down or unreachable. */
    RUNTIME_UNAVAILABLE(true, false, "The sandbox could not be started"),

    // --- Credentials. An operator fixes the registry. ---

    /** The forge or the model provider refused the credential. An answer, not a blip. */
    CREDENTIAL_REJECTED(false, true, "The credential of the run was refused"),

    /**
     * The model vendor limited the run's credential (a 429 on a model call). A seat rests until the vendor's reset;
     * a key is not rested.
     */
    CREDENTIAL_RATE_LIMITED(false, true, "The credential of the run reached a limit of the model vendor"),

    /** Every member of the harness credential pool is exhausted or rejected (FR-F12). */
    ALL_CREDENTIALS_EXHAUSTED(false, true, "No harness credential was available"),

    // --- The agent ran. Read the run. ---

    /**
     * The agent ran to completion and did not deliver. Not retryable: the same prompt against the
     * same commit produces the same result, and the model has already been paid for.
     */
    AGENT_FAILED(false, true, "The agent stopped with an error"),

    /**
     * The model provider errored or returned nothing at all, so the agent never got its answer.
     *
     * <p>Separate from {@link #AGENT_FAILED} because the two send different people to different
     * places and deserve opposite retry answers. An outage clears; an agent that ran and failed the
     * task will fail it again. Collapsing them cost the retry that a provider blip should get.
     */
    MODEL_UNAVAILABLE(true, true, "The model provider returned an error or no answer"),

    /** The agent outlived its wall clock and was stopped. */
    AGENT_TIMEOUT(false, true, "The agent ran out of time"),

    /**
     * A specification or plan run ended without handing over its artifact file, or handed over one the publisher
     * refused (M4 slice 3). Not retryable by the worker: the same prompt is likely to end the same way, and the
     * model has been paid for; the orchestrator offers its own automatic retry.
     */
    ARTIFACT_MISSING(false, true, "The agent handed over no result"),

    /** The agent's egress was blocked, so it could not reach the model or a dependency. */
    BLOCKED_EGRESS(true, true, "A network request of the agent was blocked"),

    // --- The sandbox died under the run. Infrastructure. ---

    /** Evicted, unreachable, out of memory, or otherwise gone before it finished. */
    SANDBOX_LOST(true, true, "The sandbox was lost while the run worked"),

    // --- Delivery. The push half. ---

    /** The init container could not clone the repository. */
    CLONE_FAILED(true, false, "The repository could not be cloned"),

    /**
     * The held checkpoint a build was to start from is gone (M4 slice 3, A2): the worker found its unit missing, or the
     * trusted init could not rebuild it. Raised before the agent starts, so nothing was bought. Not retryable here: a
     * plan step never falls back to the base, and the orchestrator opens the verify gate instead.
     */
    CHECKPOINT_MISSING(false, false, "The saved build to start from is gone"),

    /** The push gate refused the change. It refuses the same tree the same way (ADR-037). */
    GATE_REFUSED(false, true, "The change was not allowed to be pushed"),

<<<<<<< HEAD
    /** The forge refused the push. Even a temporary refusal never authorizes a new build. */
    PUSH_REJECTED(false, true),
=======
    /** The forge rejected the push for a reason that is not a stale parent. It will reject it again. */
    PUSH_REJECTED(false, true, "The forge rejected the push"),
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

    /**
     * A network, DNS or TLS fault prevented a definitive response. Delivery may be unknown.
     *
     * <p>Distinct from {@link #PUSH_REJECTED} because the forge never answered, so the same push
     * may well succeed. Collapsing the two answered "never retry" for a transient fault, which is
     * the opposite of what {@link #CLONE_FAILED} already answers for the identical condition on the
     * way in.
     */
    PUSH_TRANSPORT_FAILED(true, true, "The connection to the forge failed during the push"),

    /** The branch moved under the run; a retry pushes the same stale parent again. */
    NON_FAST_FORWARD(false, true, "The branch moved while the run worked"),

    /** A bundle reached the handoff and could not be read as one. */
    BUNDLE_UNREADABLE(false, true, "The commits of the agent could not be read"),

    /** A commit the agent made never reached a bundle. */
    DROPPED_COMMIT(false, true, "A commit of the agent was not handed over"),

    /**
     * A plan step's checkpoint does not descend from the head it started from (M4 slice 3, A2): the history was
     * rewritten under the chain. The agent ran, and the held publisher refuses the checkpoint.
     */
    START_NOT_DESCENDED(false, true, "The build does not continue from the commit it started at"),

    // --- The control plane itself. Our bug, or our infrastructure. ---

    /** Finalization failed, so the workspace is preserved rather than destroyed (FR-F7). */
    SALVAGE_FAILED(false, true, "The end of the run could not be read"),

    /**
     * The broker refused the dispatch outright, so the record never reached a partition.
     *
     * <p>Not "never acknowledged" -- that is {@link #DISPATCH_UNCERTAIN} one line below, and the two
     * were briefly documented as the same condition. This one is the CERTAIN miss: a serializer that
     * threw, a payload over the topic limit, an authorization failure. It is the only failure cause a
     * retried dispatch re-arms, which is why the distinction has to hold.
     */
    DISPATCH_FAILED(true, false, "The run was not sent to a run worker"),

    /** Dispatch may or may not have landed, and an operator must resolve which (FR-F10). */
    DISPATCH_UNCERTAIN(false, true, "It is not known whether the run started"),

    /** An operator or a policy cancelled the run (FR-F6). */
    CANCELLED(false, true, "The run was cancelled"),

    /** The worker failed for a reason of its own that is none of the above. */
    WORKER_FAILED(true, true, "The run worker failed"),

    /**
     * The broker refused the run's result, in full and again compacted.
     *
     * <p>Not retryable, and not an alias of {@link #WORKER_FAILED}, which answers the opposite: a
     * re-run produces a result refused again for the same reason. An operator raises the record
     * limit; nobody re-runs anything. Different person, different action, so its own value.
     */
    RESULT_UNPUBLISHABLE(false, true, "The result of the run could not be sent"),

    /**
     * A wire value this version does not recognise.
     *
     * <p>Not choosable by a writer: it exists so an unknown string has somewhere to land instead of
     * throwing, and a writer that selected it would be recording "we did not look", which is
     * exactly what FR-F9 forbids.
     */
<<<<<<< HEAD
    UNCLASSIFIED(false, true);

    /**
     * Every alias that maps onto a value, from the vocabularies that reach the wire.
     *
     * <p>The harness names a failure in its own terms and the publisher in its own; both are older
     * than this set and neither should be forced to adopt it, because each is meaningful inside its
     * own module. The translation belongs here, where the wire vocabulary is defined.
     */
    private static final Map<String, RunFailureCause> ALIASES = Map.ofEntries(
            // spire-harness FailureCause: the agent's own words for "ran, did not deliver".
            Map.entry("PROVIDER_ERROR", MODEL_UNAVAILABLE),
            Map.entry("NO_MODEL_RESPONSE", MODEL_UNAVAILABLE),
            Map.entry("HARNESS_EXIT_NONZERO", AGENT_FAILED),
            Map.entry("TIMED_OUT", AGENT_TIMEOUT),
            Map.entry("OUT_OF_MEMORY", SANDBOX_LOST),
            Map.entry("EVICTED", SANDBOX_LOST),
            Map.entry("SANDBOX_UNREACHABLE", SANDBOX_LOST),
            Map.entry("PUSH_GATE_REFUSED", GATE_REFUSED),
            // spire-publisher outcome JSON.
            // Held publication failed its authority/head gate after the build already ran.
            // Repeating the same permit cannot repair either refusal; measured usage still counts.
            Map.entry("PUBLICATION_PERMIT_EXPIRED", GATE_REFUSED),
            Map.entry("PERMITTED_HEAD_UNAVAILABLE", GATE_REFUSED),
            // M4 land fix: the item branch moved after approval, read before the push; a stale parent by name.
            Map.entry("REMOTE_HEAD_MOVED", NON_FAST_FORWARD),
            // M4 land fix: the permit's merged base tip cannot excuse the base's paths, so the gate cannot pass it.
            Map.entry("BASE_TIP_UNAVAILABLE", GATE_REFUSED),
            // The agent left conflict marks of the init's base merge, so the gate published nothing.
            Map.entry("MERGE_UNRESOLVED", GATE_REFUSED),
            Map.entry("PUSH_FAILED", PUSH_TRANSPORT_FAILED),
            // These classify the reported fault only. Held publication still reconciles the
            // original outcome before deciding whether the commit reached the branch.
            Map.entry("REFUSAL_UNRESOLVED", PUSH_REJECTED),
            Map.entry("MOVEMENT_UNRESOLVED", NON_FAST_FORWARD),
            Map.entry("TRANSPORT_UNRESOLVED", PUSH_TRANSPORT_FAILED),
            // An unchanged head alone has no more specific cause than PUBLISHER_FAILED.
            Map.entry("REMOTE_HEAD_UNCHANGED", WORKER_FAILED),
            Map.entry("HANDOFF_LOST", CHECKPOINT_MISSING),
            Map.entry("PUBLISHER_FAILED", WORKER_FAILED),
            Map.entry("VERIFY_PREPARE_FAILED", CLONE_FAILED));

    /**
     * Canonical names and aliases in one lookup.
     *
     * <p>{@code toUnmodifiableMap} throws on a duplicate key, so an alias that shadows a canonical
     * name fails at class initialisation rather than quietly winning at runtime.
     */
    private static final Map<String, RunFailureCause> BY_WIRE_VALUE = Stream.concat(
                    Stream.of(values()).map(cause -> Map.entry(cause.name(), cause)),
                    ALIASES.entrySet().stream())
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
=======
    UNCLASSIFIED(false, true, "The run failed for a reason this version does not know");
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

    private final boolean retryable;

    private final boolean agentMayHaveSpent;

    private final String title;

    RunFailureCause(boolean retryable, boolean agentMayHaveSpent, String title) {
        this.retryable = retryable;
        this.agentMayHaveSpent = agentMayHaveSpent;
        this.title = title;
    }

    /**
     * The cause as a sentence for a person, without a full stop. The one home of these words: the run page, the review page
     * and the note under a review thread all take them from here (artyomsv/code-spire#626).
     */
    public String title() {
        return title;
    }

    /**
     * A wire value in words with its code, as {@code The agent stopped with an error [AGENT_FAILED]}. A value this version
     * does not know keeps its own word, which is all there is to look for.
     */
    public static String describe(String wireValue) {
        RunFailureCause cause = of(wireValue);
        String code = cause == UNCLASSIFIED && wireValue != null && !wireValue.isBlank() ? wireValue.strip() : cause.name();
        return cause.title + " [" + code + "]";
    }

    /**
     * Whether retrying this run could plausibly reach a different outcome.
     *
     * <p>A property of the cause, never of the caller. Every publisher failure used to be reported
     * retryable, so a run refused for a reason that will refuse it identically next time was retried
     * at the full price of another agent run.
     */
    public boolean isRetryable() {
        return retryable;
    }

    /**
     * Whether the agent could have bought tokens before this failure.
     *
     * <p>The charge ledger needs it. A failure is normally NOT a free outcome — an agent can
     * work for an hour and then have its push rejected — so a run that failed is charged like
     * one that succeeded. But five causes are raised before the agent's first token, and a
     * zero-token row for those is not a harmless extra: the deployment-wide cap counts
     * {@code COUNT(DISTINCT call_ref)} as well as summing money, so a daemon outage failing
     * every dispatch in seconds would spend the whole call budget on runs that bought nothing —
     * and that budget gates the review pipeline too. A control firing for the wrong reason,
     * which is the same defect as one that never fires.
     *
     * <p><b>The default is true, deliberately.</b> Losing a real charge is the failure this axis
     * exists beside, so anything ambiguous charges: a rejected credential may be the forge's
     * rather than the model's, an exhausted pool means earlier members were paid, and an
     * uncertain dispatch may well have run. Only a cause that provably precedes the agent
     * answers false.
     */
    public boolean agentMayHaveSpent() {
        return agentMayHaveSpent;
    }

    /** Whether a writer may select this cause. False only for {@link #UNCLASSIFIED}. */
    public boolean isChoosable() {
        return this != UNCLASSIFIED;
    }

    /**
     * The cause a wire value names, or {@link #UNCLASSIFIED} if this version does not know it.
     *
     * <p>Never throws. See the class note: a value we cannot interpret is answered at the boundary
     * that receives it, because throwing here would fail a run that has already been paid for.
     */
    public static RunFailureCause of(String wireValue) {
        if (wireValue == null || wireValue.isBlank()) {
            return UNCLASSIFIED;
        }
        return RunFailureWireNames.causeOf(wireValue).orElse(UNCLASSIFIED);
    }

    /** The names a writer may legitimately produce, for a check that wants to enumerate them. */
    public static Set<String> choosableNames() {
        return Stream.of(values())
                .filter(RunFailureCause::isChoosable)
                .map(Enum::name)
                .collect(Collectors.toUnmodifiableSet());
    }
}
