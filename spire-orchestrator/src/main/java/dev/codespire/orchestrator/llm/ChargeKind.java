package dev.codespire.orchestrator.llm;

/**
 * Which paid call a charge belongs to. An enum rather than a string because the ledger's {@code kind}
 * CHECK lists these names verbatim: a typo'd literal would otherwise pass compilation and fail the
 * INSERT at runtime, dead-lettering a result whose money has already been spent.
 */
public enum ChargeKind {
    /** The review generation call. */
    REVIEW,
    /** The ADR-019 reconcile call that verdicts a prior run's findings. */
    RECONCILE,
    /** A conversation follow-up answer. */
    FOLLOWUP,
    /**
     * The API review's verify call (review quality increment 7c), which checks the review's findings against the diff
     * before they are posted. Admitted by the V128 {@code llm_charge_kind} CHECK.
     */
    VERIFY,
    /**
     * A factory run that builds a work item or a REST request: one agent, one wall clock, one branch.
     *
     * <p>The run is charged as ONE call although the agent made many model calls inside its
     * sandbox. That is not an approximation glossed over — the harness reports only its own
     * totals and the worker never sees the individual calls, so a finer grain would be invented
     * rather than measured.
     */
    BUILD,
    /**
     * A factory run dispatched to fix a review finding (FR-F27).
     *
     * <p>Its own kind rather than a BUILD, because the two answer different questions of the same
     * ledger: what a repository costs to build against, versus what the reviewer costs when it fixes
     * what it finds. Collapsing them would make the second unanswerable, and it is the one M2 exists
     * to make true. The V42 CHECK has admitted this value since the ledger learned about runs.
     */
    FIX,
    /**
     * A read-only factory run that writes a work item's specification (M4). Charged under the
     * {@link ChargeCapability#BUILD} capability like every run: spec and plan are in the Build pack
     * ({@code docs/factory/PACKAGING.md} section 2), and only the kind tells them apart. The V42
     * {@code llm_charge_kind} CHECK has admitted this value since the ledger learned about runs.
     */
    SPEC,
    /** A read-only factory run that writes a work item's plan (M4). Charged like {@link #SPEC}. */
    PLAN
}
