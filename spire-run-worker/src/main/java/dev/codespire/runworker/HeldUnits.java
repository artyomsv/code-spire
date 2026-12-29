package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import java.util.Optional;

/**
 * The unit of a held build, for whoever checks, publishes or stops it. On an arm whose unit goes with its work
 * ({@link PublicationRuntime#unitOutlivesItsWork}) a build that a build store has may have no unit here, and is then named by
 * its run.
 */
final class HeldUnits {

    private final RunRuntime runtime;

    private final StoredBuilds stored;

    HeldUnits(RunRuntime runtime, StoredBuilds stored) {
        this.runtime = runtime;
        this.stored = stored;
    }

    /** The unit that this worker's arm lists. */
    Optional<RunHandle> local(String runId) {
        return runtime.discoverUnits().stream().filter(handle -> handle.runId().equals(runId)).findFirst();
    }

    /** What a check, a publisher and their removal are made for; empty when this worker cannot reach the build. */
    Optional<RunHandle> usable(String runId) {
        Optional<RunHandle> unit = local(runId);
        return unit.isPresent() ? unit : withoutAUnit(runId);
    }

    /**
     * The same for a row that a recovery reads. When everything of a build was pruned from its disk, no list has it. The mark
     * in the row then still says that its publisher was started, and somebody must report what became of it.
     */
    Optional<RunHandle> recoverable(WorkRunStore.Held held, PublicationPlaces places) {
        String runId = held.execution().runId();
        Optional<RunHandle> unit = usable(runId);
        boolean isUnlisted = unit.isEmpty() && "publishing".equals(held.state())
                && runtime instanceof PublicationRuntime publication && !publication.unitOutlivesItsWork();
        return isUnlisted && places.of(held.permit()).filter(PublicationPlaces.Chosen::isStarted).isPresent()
                ? Optional.of(named(runId)) : unit;
    }

    /**
     * The same for a permit. A unit that is here must also carry its hold. When it carries none it is looked for again: the
     * disk of a build in a store can go between the list and the question, and its permit must still be answered.
     */
    Optional<RunHandle> publishable(String runId) {
        if (!(runtime instanceof PublicationRuntime publication)) {
            return Optional.empty();
        }
        Optional<RunHandle> unit = local(runId);
        if (unit.isPresent() && publication.publicationHeld(unit.orElseThrow())) {
            return unit;
        }
        return unit.isPresent() && local(runId).isPresent() ? Optional.empty() : withoutAUnit(runId);
    }

    /** Only for a build of this arm: on another arm its unit may be whole, and its own worker has the build. */
    private Optional<RunHandle> withoutAUnit(String runId) {
        return runtime instanceof PublicationRuntime publication && !publication.unitOutlivesItsWork()
                && stored.isKeptBy(runId, runtime.type()) ? Optional.of(named(runId)) : Optional.empty();
    }

    /**
     * Stops an abandoned build. Its agent must be known to have been stopped before the build is called abandoned: a kill that
     * did not work, or a look that failed, leaves both to the next pass.
     *
     * @throws RuntimeException when something of it may still work
     */
    static void stopForCertain(PublicationRuntime runtime, RunHandle unit) {
        runtime.cancel(unit);
        if (runtime.hasLiveProcess(unit)) {
            throw new IllegalStateException("The abandoned build " + unit.runId() + " still has a live process");
        }
    }

    /** Stops whatever works on a held build: its own unit, a check, an upload, a publisher. */
    void cancel(String runId) {
        if (runtime instanceof PublicationRuntime publication) {
            local(runId).filter(publication::publicationHeld).ifPresent(publication::cancelRequested);
            cancelUnlisted(runtime, runId);
        }
    }

    /** A check is no unit, so the check of a build that has nothing else here is in no list. It is asked for by its run. */
    static void cancelUnlisted(RunRuntime runtime, String runId) {
        if (!(runtime instanceof PublicationRuntime publication) || publication.unitOutlivesItsWork()) {
            return;
        }
        RunHandle handle = named(runId);
        if (publication.publicationHeld(handle)) {
            publication.cancel(handle);
        }
    }

    private static RunHandle named(String runId) {
        return new RunHandle(runId, runId);
    }
}
