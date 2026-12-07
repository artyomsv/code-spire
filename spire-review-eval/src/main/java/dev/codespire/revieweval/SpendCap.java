package dev.codespire.revieweval;

/**
 * The run's spend cap. Before each batch of paid calls the caller asks with the batch's estimate from the catalog
 * price; the batch starts only when what was spent plus that estimate stays within the cap. A call whose cost could not
 * be established stops every later call: spending can then no longer be told apart from the cap. Thread-safe, so the
 * parallel agent calls of one review can record into it.
 */
public final class SpendCap {

    private final long capMillicents;
    private long spentMillicents;
    private boolean costUnknown;

    public SpendCap(long capMillicents) {
        if (capMillicents <= 0) {
            throw new IllegalArgumentException("A spend cap must be above zero, not " + capMillicents);
        }
        this.capMillicents = capMillicents;
    }

    /** Raised before a call is sent, never after: the call it names was not made. */
    public static final class Reached extends RuntimeException {

        Reached(String message) {
            super(message);
        }
    }

    /**
     * Allows the next calls when their estimate fits under the cap.
     *
     * @throws Reached when it does not, or when an earlier call's cost is unknown
     */
    public synchronized void admit(long estimateMillicents) {
        if (costUnknown) {
            throw new Reached("an earlier call's cost could not be established, so the spend cannot be checked");
        }
        if (estimateMillicents < 0 || spentMillicents + estimateMillicents > capMillicents) {
            throw new Reached("the next calls, estimated at " + Money.usd(estimateMillicents) + ", would take the "
                    + Money.usd(spentMillicents) + " spent past the " + Money.usd(capMillicents) + " cap");
        }
    }

    /** Counts one call's cost; null marks it unknown, which stops every later call. */
    public synchronized void record(Long costMillicents) {
        if (costMillicents == null) {
            costUnknown = true;
        } else {
            spentMillicents += costMillicents;
        }
    }

    public synchronized long spentMillicents() {
        return spentMillicents;
    }

    public synchronized boolean costUnknown() {
        return costUnknown;
    }

    public long capMillicents() {
        return capMillicents;
    }
}
