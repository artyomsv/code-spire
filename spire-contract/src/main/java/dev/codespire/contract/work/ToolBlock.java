package dev.codespire.contract.work;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * One tool version as a published image layer, with what a check needs to use it. An approval binds these values, not
 * the tool's name, so an approved check runs the same bytes after a later release rebuilds the tool.
 *
 * @param image the layer's image by digest, {@code repository@sha256:…}
 * @param path the {@code PATH} entries it adds, in the order given
 * @param environment the variables it sets; a value may be empty. Kept in name order so that a hash over them is stable
 */
public record ToolBlock(String id, String image, List<String> path, Map<String, String> environment) {

    /** No real reference is near it. The match goes deeper with each part, so a very long one would end the stack. */
    private static final int LONGEST_REFERENCE = 512;

    private static final String HOST_PART = "[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?";

    // A host has a dot or a port, or is localhost. Without that a runtime reads the first word as a part of the path
    // and asks a registry of its own choice.
    private static final String HOST = "(?:" + HOST_PART + "(?:\\." + HOST_PART + ")+(?::[0-9]{1,5})?|"
            + HOST_PART + ":[0-9]{1,5}|localhost)";

    private static final String PATH_PART = "[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*";

    private static final Pattern PINNED = Pattern.compile(HOST + "(?:/" + PATH_PART + ")+"
            + "(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?@sha256:[0-9a-f]{64}");

    /** An image keeps a variable as {@code name=value}, so a name with "=" would set another variable. */
    private static final Pattern VARIABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    public ToolBlock {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("A tool block has an id");
        if (!isPinned(image)) throw new IllegalArgumentException("A tool block names its image by digest");
        path = path == null ? List.of() : List.copyOf(path);
        TreeMap<String, String> sorted = new TreeMap<>(environment == null ? Map.of() : environment);
        sorted.forEach((name, value) -> {
            Objects.requireNonNull(value, "An environment variable has a value");
            if (!VARIABLE.matcher(name).matches())
                throw new IllegalArgumentException("An environment variable has a name of letters, digits and _");
            if (value.indexOf('\0') >= 0) throw new IllegalArgumentException("An environment value holds no NUL");
        });
        environment = Collections.unmodifiableMap(sorted);
    }

    /**
     * Whether the reference is {@code host[:port]/path[:tag]@sha256:…}: a whole image reference with its registry,
     * named by digest and never by a tag alone.
     */
    public static boolean isPinned(String image) {
        return image != null && image.length() <= LONGEST_REFERENCE && PINNED.matcher(image).matches();
    }
}
