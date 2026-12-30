package dev.codespire.contract.event;

import dev.codespire.contract.work.HarnessPayer;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A permit came to nothing. Either the build store that holds the build gave no answer: the run worker did not take the
 * permit, or it took it and its publisher could not get the build. Or the run worker could not make the publisher ready,
 * which says nothing about the store: {@code cause} tells the two apart. Nothing was pushed: the build is ready, and the
 * delivery is tried again later. It is not the outcome of a run.
 *
 * @param attemptId      the delivery that the permit was for
 * @param permitIssuedAt when that permit was issued: one delivery can send several permits, and a late message about an
 *                       old one must not take back a newer one
 * @param cause          null when the store gave no answer, and in every message of an older run worker; else why the
 *                       publisher could not be started ({@link #PUBLISHER_NOT_READY}, {@link #PUBLISHER_IMAGE_PULL},
 *                       {@link #FAULT_BEFORE_THE_CLAIM} or {@link #HELD_ELSEWHERE})
 */
public record RunWorkStoreUnavailable(String runId, UUID attemptId, Instant permitIssuedAt, String cause)
        implements RunResult {

    /** An old network policy did not go in time, for example, or the publisher of the last permit could not be removed. */
    public static final String PUBLISHER_NOT_READY = "publisher_not_ready";

    /** Docker needs to pull the publisher image for a stored build before the worker can claim a fresh permit. */
    public static final String PUBLISHER_IMAGE_PULL = "publisher_image_pull";

    /**
     * The permit lost time before a publisher was asked for. The runtime or the database gave no answer, or the permit waited
     * for the permits before it. Either that left too little of it for a publisher, or a drained or stopping worker gave it
     * back after that; then most of its life can be left.
     */
    public static final String FAULT_BEFORE_THE_CLAIM = "fault_before_the_claim";

    /** Another host still has the build on its disk, and this one could not read it from the build store. */
    public static final String HELD_ELSEWHERE = "held_elsewhere";

    public RunWorkStoreUnavailable {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(permitIssuedAt, "permitIssuedAt");
    }

    /** The store gave no answer. */
    public RunWorkStoreUnavailable(String runId, UUID attemptId, Instant permitIssuedAt) {
        this(runId, attemptId, permitIssuedAt, null);
    }

    /** A cause that this version does not know does not blame the store either. */
    public boolean blamesTheStore() {
        return cause == null;
    }

    /** Never charged, so it names nobody. */
    @Override
    public RunWorkStoreUnavailable withPayer(HarnessPayer member) {
        return this;
    }
}
