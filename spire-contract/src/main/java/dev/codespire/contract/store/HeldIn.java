package dev.codespire.contract.store;

import java.util.Objects;
import java.util.UUID;

/**
 * Where the work of a finished build is kept.
 *
 * @param storeId the build store, null on a disk
 * @param host    which hosts can read the build ({@link HostPlace}): the one that holds the disk, or the arm alone when each
 *                host of it can. Null when nobody said it
 * @param why     why the build is on a disk although a build store was selected, as a word for a screen to explain;
 *                null when no store was selected, and in a store
 */
public record HeldIn(Kind kind, UUID storeId, String host, String why) {

    public enum Kind { DISK, STORE }

    /** This run worker does not put a finished build in a build store. */
    public static final String NOT_SUPPORTED = "not_supported";

    /** The run worker could not open the store that came with the command. */
    public static final String UNREADABLE = "store_unreadable";

    /** The container that uploads ended and did not say how. */
    public static final String NO_REPORT = "no_report";

    public HeldIn {
        Objects.requireNonNull(kind, "kind");
        if ((kind == Kind.STORE) != (storeId != null)) {
            throw new IllegalArgumentException("only a build in a build store names a store");
        }
        if (why != null && (kind == Kind.STORE || !why.matches("[a-z_]{1,64}"))) {
            throw new IllegalArgumentException("why is one word, and only for a build on a disk");
        }
    }

    public static HeldIn disk(String why) {
        return new HeldIn(Kind.DISK, null, null, why);
    }

    public static HeldIn store(UUID storeId) {
        return new HeldIn(Kind.STORE, storeId, null, null);
    }

    public HeldIn at(String place) {
        return new HeldIn(kind, storeId, place, why);
    }
}
