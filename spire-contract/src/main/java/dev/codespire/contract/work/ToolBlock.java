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
 * @param environment the variables it sets, kept in name order so that a hash over them is stable
 */
public record ToolBlock(String id, String image, List<String> path, Map<String, String> environment) {

    private static final Pattern PINNED = Pattern.compile("[^@\\s]+@sha256:[0-9a-f]{64}");

    public ToolBlock {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("A tool block has an id");
        if (!isPinned(image)) throw new IllegalArgumentException("A tool block names its image by digest");
        path = path == null ? List.of() : List.copyOf(path);
        TreeMap<String, String> sorted = new TreeMap<>(environment == null ? Map.of() : environment);
        sorted.values().forEach(value -> Objects.requireNonNull(value, "An environment variable has a value"));
        environment = Collections.unmodifiableMap(sorted);
    }

    /** Whether the reference names an image by its digest, never by a tag alone. */
    public static boolean isPinned(String image) {
        return image != null && PINNED.matcher(image).matches();
    }
}
