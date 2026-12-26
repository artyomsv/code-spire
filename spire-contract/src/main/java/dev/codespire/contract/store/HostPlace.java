package dev.codespire.contract.store;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The name of a host that makes run units: the arm in lower case, a colon, and what the host calls itself. The arm is part of
 * it, so hosts of two arms are never the same one.
 */
public final class HostPlace {

    private static final Pattern VALID = Pattern.compile("[a-z]{2,20}(:[A-Za-z0-9][A-Za-z0-9:._-]{0,127})?");

    private HostPlace() {
    }

    public static String host(String arm, String id) {
        return arm.toLowerCase(Locale.ROOT) + ":" + id;
    }

    public static boolean isValid(String place) {
        return place != null && VALID.matcher(place).matches();
    }
}
