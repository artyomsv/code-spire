package dev.codespire.contract.event;

import dev.codespire.contract.work.HarnessPayer;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A permit came to nothing, because the build store that holds the build gave no answer. The run worker did not take the
 * permit, or it took it and its publisher could not get the build. A run worker on Kubernetes also says so when it could not
 * open the network of the publisher in time, because an old policy did not go or the API server did not make the policy, and
 * started none. Nothing was pushed: the build is ready, and the
 * delivery is tried again later. It is not the outcome of a run.
 *
 * @param attemptId      the delivery that the permit was for
 * @param permitIssuedAt when that permit was issued: one delivery can send several permits, and a late message about an
 *                       old one must not take back a newer one
 */
public record RunWorkStoreUnavailable(String runId, UUID attemptId, Instant permitIssuedAt) implements RunResult {

    public RunWorkStoreUnavailable {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(permitIssuedAt, "permitIssuedAt");
    }

    /** Never charged, so it names nobody. */
    @Override
    public RunWorkStoreUnavailable withPayer(HarnessPayer member) {
        return this;
    }
}
