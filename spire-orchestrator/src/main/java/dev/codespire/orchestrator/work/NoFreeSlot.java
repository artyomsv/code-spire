package dev.codespire.orchestrator.work;

/**
 * A claim found no slot for its row: none is free, another orchestrator is counting them now, or the free one belongs to
 * a row of another repository, because runs started or ended since the pass read its counts. The claim's transaction
 * ends with nothing written, so the row waits as before. {@link FactoryQueue} ends its pass on it: the rows further back
 * would go out of order, and the next pass, seconds later, orders all of them again.
 */
final class NoFreeSlot extends RuntimeException {

    NoFreeSlot() {
        super("no free slot for this row now", null, false, false);
    }
}
