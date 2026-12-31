package dev.codespire.imagestore;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One way to log in that a registry offers in {@code WWW-Authenticate}. One field can hold several, and a comma stands
 * between two of them, between two parameters, and in a quoted value.
 *
 * @param parameters by lower-case name
 */
record Challenge(String scheme, Map<String, String> parameters) {

    /** A word with a value is a parameter. A word alone begins the next challenge. */
    private static final Pattern WORD = Pattern.compile(
            "([!#$%&'*+.^_`|~0-9A-Za-z-]+)(?:\\s*=\\s*(?:\"((?:[^\"\\\\]++|\\\\.)*+)\"|([^\\s,\"]*)))?");

    private static final Pattern ESCAPED = Pattern.compile("\\\\(.)");

    /** A registry needs a few hundred characters. */
    private static final int LONGEST_FIELD = 8 * 1024;

    static List<Challenge> parse(List<String> fields) {
        List<Challenge> challenges = new ArrayList<>();
        for (String field : fields) {
            if (field.length() <= LONGEST_FIELD) {
                challenges.addAll(parse(field));
            }
        }
        return challenges;
    }

    private static List<Challenge> parse(String field) {
        List<Challenge> challenges = new ArrayList<>();
        Matcher word = WORD.matcher(field);
        while (word.find()) {
            String value = word.group(2) == null ? word.group(3) : ESCAPED.matcher(word.group(2)).replaceAll("$1");
            if (value == null) {
                challenges.add(new Challenge(word.group(1), new HashMap<>()));
            } else if (!challenges.isEmpty()) {
                challenges.getLast().parameters().putIfAbsent(word.group(1).toLowerCase(Locale.ROOT), value);
            }
        }
        return challenges;
    }

    boolean is(String other) {
        return scheme.equalsIgnoreCase(other);
    }

    /** Whether a token can be asked for there at all: an HTTPS address with a host. The address is checked at the call. */
    boolean hasUsableRealm() {
        try {
            URI realm = URI.create(parameters.getOrDefault("realm", ""));
            return "https".equalsIgnoreCase(realm.getScheme()) && realm.getHost() != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** The registry knows who is asking, and that one may not do this. */
    boolean isTooLittle() {
        return is("Bearer") && "insufficient_scope".equals(parameters.get("error"));
    }
}
