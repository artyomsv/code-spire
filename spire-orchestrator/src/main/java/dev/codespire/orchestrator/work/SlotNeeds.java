package dev.codespire.orchestrator.work;

import dev.codespire.contract.store.HostPlace;

/**
 * Which run workers can take a command.
 *
 * @param place  the hosts that can read the build which the command checks or goes on from ({@link HostPlace}), or null for any
 * @param images whether the worker must make the images of the checks. One of an older version cannot, and it would run such
 *               a check in the agent image
 */
record SlotNeeds(String place, boolean images) {

    static final SlotNeeds ANY = new SlotNeeds(null, false);

    /** What counts of a worker that takes builds. The host is null when it does not say it. */
    record Taker(String host, boolean makesImages) {
    }

    static SlotNeeds of(String place) {
        return new SlotNeeds(place, false);
    }

    boolean isAny() {
        return equals(ANY);
    }

    /** The same command for a worker that makes no images: what is left is the host. */
    SlotNeeds withoutImages() {
        return of(place);
    }

    boolean admits(Taker worker) {
        return HostPlace.admits(place, worker.host()) && (!images || worker.makesImages());
    }
}
