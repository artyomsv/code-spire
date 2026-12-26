package dev.codespire.contract.store;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The name of a host that makes run units: the arm in lower case, a colon, and what the host calls itself. The arm is part of
 * it, so hosts of two arms are never the same one.
 *
 * <p>The place of a finished build is the host that can read it, or the arm alone when each host of that arm can.
 */
public final class HostPlace {

    private static final Pattern VALID = Pattern.compile("[a-z]{2,20}(:[A-Za-z0-9][A-Za-z0-9:._-]{0,127})?");

    private HostPlace() {
    }

    public static String host(String arm, String id) {
        return arm.toLowerCase(Locale.ROOT) + ":" + id;
    }

    /** The place of a build that each host of the arm can read. */
    public static String anyOf(String arm) {
        return arm.toLowerCase(Locale.ROOT);
    }

    public static boolean isValid(String place) {
        return place != null && VALID.matcher(place).matches();
    }

    public static boolean isHost(String name) {
        return isValid(name) && name.contains(":");
    }

    /**
     * Whether the host can read a build of this place. Yes when nobody said the one or the other: a worker or a build of an
     * older version.
     */
    public static boolean admits(String place, String host) {
        return place == null || host == null || place.equals(host) || !place.contains(":") && host.startsWith(place + ":");
    }
}
