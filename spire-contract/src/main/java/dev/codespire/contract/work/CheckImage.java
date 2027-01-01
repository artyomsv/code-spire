package dev.codespire.contract.work;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.Comparator;
import java.util.List;

/**
 * The image a check command runs in: the agent image of the build, or a base image with tool blocks on it.
 *
 * @param base the base image by digest; null is the agent image
 * @param blocks the tools on the base, kept in id order: the same choice is the same value and the same layer order
 */
public record CheckImage(String base, List<ToolBlock> blocks) {

    /** No tools: the check runs in the agent image of the build. */
    public static final CheckImage AGENT = new CheckImage(null, List.of());

    public CheckImage {
        blocks = blocks == null ? List.of() : blocks.stream().sorted(Comparator.comparing(ToolBlock::id)).toList();
        // Sorted by id, so two blocks with one id would keep the given order, and the key would follow it.
        if (blocks.stream().map(ToolBlock::id).distinct().count() != blocks.size())
            throw new IllegalArgumentException("A tool block is in an image once");
        if (base == null && !blocks.isEmpty()) throw new IllegalArgumentException("Tool blocks need a base image");
        if (base != null && !ToolBlock.isPinned(base))
            throw new IllegalArgumentException("A base image is named by digest");
        // "No tools" is the agent image, so a bare base would be a second spelling of it.
        if (base != null && blocks.isEmpty()) throw new IllegalArgumentException("A base image carries tool blocks");
    }

    @JsonIgnore
    public boolean isAgent() {
        return base == null;
    }

    /**
     * The name of the image these parts make: 64 hex characters, equal for equal parts in every repository. Each part
     * has its length in front and each list its count, so different parts never read alike.
     */
    public String key() {
        if (isAgent()) throw new IllegalStateException("The agent image is not made from parts and has no key");
        StringBuilder value = new StringBuilder();
        part(value, "v1");
        appendParts(value);
        return WorkPreparation.digest(value.toString());
    }

    /**
     * Everything that decides what this image holds, and nothing for a person, as the id of a tool is. The bindings of
     * open approvals hash these parts too, so another order or another part here would end each approval with tools.
     */
    void appendParts(StringBuilder value) {
        part(value, isAgent() ? "" : base);
        value.append(blocks.size()).append('#');
        for (ToolBlock block : blocks) {
            part(value, block.image());
            value.append(block.path().size()).append('#');
            for (String entry : block.path()) part(value, entry);
            value.append(block.environment().size()).append('#');
            block.environment().forEach((name, set) -> {
                part(value, name);
                part(value, set);
            });
        }
    }

    private static void part(StringBuilder value, String part) {
        value.append(part.length()).append(':').append(part);
    }
}
