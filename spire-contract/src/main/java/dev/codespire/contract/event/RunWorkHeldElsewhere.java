package dev.codespire.contract.event;

import dev.codespire.contract.work.HarnessPayer;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A run worker got work that needs a finished build which another host has, and gave the work back. Nothing was claimed and
 * nothing was started, so the same command can be sent again, to a host that can read the build. It is not the outcome of a run.
 *
 * <p>For a permit it says only where the build is: the permit itself comes back as {@link RunWorkStoreUnavailable}. A run worker
 * also says it unasked of a finished build: then {@code runId} is {@code heldRunId}, {@code attemptId} is that build's own, and
 * nothing goes back.
 *
 * @param runId     the run of the command: for a check and for a permit, the build that it is about
 * @param attemptId the attempt of that build, check or delivery
 * @param heldRunId the build that was needed: the same as {@code runId}, but for a build that starts from another one
 * @param place     which hosts can read it, as {@link dev.codespire.contract.store.HostPlace} writes it
 * @param expiresAt of a check, the end that its command brought. It says which send this answers: a check that was sent again
 *                  has another end. Null for a build, for a permit and for a command without an end
 * @param dispatchedAt the same for a build: {@link dev.codespire.contract.command.RunCommand.ExecuteWorkRun#dispatchedAt} of its
 *                  command. Null for a check, for a permit and for a command that did not have it
 * @param placeOrder a number that grows with each look of a run worker at the build. A place with a lower one is older, and
 *                  must not replace a later one: two answers about one build can travel under two keys. Null from an older worker,
 *                  and from another arm once the disk was dropped. It then never replaces a place that has a number
 */
public record RunWorkHeldElsewhere(String runId, UUID attemptId, String heldRunId, String place, Instant expiresAt,
                                   Instant dispatchedAt, Long placeOrder) implements RunResult {

    /** An answer that names no send of a build, and does not say how new its place is. */
    public RunWorkHeldElsewhere(String runId, UUID attemptId, String heldRunId, String place, Instant expiresAt) {
        this(runId, attemptId, heldRunId, place, expiresAt, null, null);
    }

    public RunWorkHeldElsewhere {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(heldRunId, "heldRunId");
        Objects.requireNonNull(place, "place");
    }

    /** The same answer to this send of a build. */
    public RunWorkHeldElsewhere toSendOf(Instant dispatched) {
        return new RunWorkHeldElsewhere(runId, attemptId, heldRunId, place, expiresAt, dispatched, placeOrder);
    }

    public RunWorkHeldElsewhere inOrder(Long order) {
        return new RunWorkHeldElsewhere(runId, attemptId, heldRunId, place, expiresAt, dispatchedAt, order);
    }

    /** Never charged, so it names nobody. */
    @Override
    public RunWorkHeldElsewhere withPayer(HarnessPayer member) {
        return this;
    }
}
