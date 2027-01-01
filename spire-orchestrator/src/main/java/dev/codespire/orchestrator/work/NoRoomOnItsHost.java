package dev.codespire.orchestrator.work;

/**
 * A claim found free slots, and none of them for its row: the build that the row goes on from can be read on other hosts only,
 * or the row is a check with tools and only other workers can make its images ({@link SlotNeeds}). Those are full, away, or their
 * partition is not known now. The claim's transaction ends with nothing written, so the row
 * waits as before. {@link FactoryQueue} goes on with the next row, unlike after {@link NoFreeSlot}: a host that is busy or away
 * for hours must not hold back the work of the other ones.
 */
final class NoRoomOnItsHost extends RuntimeException {

    NoRoomOnItsHost() {
        super("no free slot on a run worker that can take this row", null, false, false);
    }
}
