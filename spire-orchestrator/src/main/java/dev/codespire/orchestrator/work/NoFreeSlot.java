package dev.codespire.orchestrator.work;

/**
 * A claim found no free slot, or another orchestrator is counting them now. The claim's transaction ends with nothing
 * written, so the row waits as before. {@link FactoryQueue} ends its pass on it: a row further back may not take a slot
 * that becomes free a moment later.
 */
final class NoFreeSlot extends RuntimeException {

    NoFreeSlot() {
        super("no run worker has a free slot", null, false, false);
    }
}
