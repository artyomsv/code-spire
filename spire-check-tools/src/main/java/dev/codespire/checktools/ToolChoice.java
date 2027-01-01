package dev.codespire.checktools;

import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The rules for the tools of one check command, and the image a good list gives. */
public final class ToolChoice {

    private ToolChoice() {
    }

    /**
     * Why the list is refused, or empty when it is good: {@code tool_unknown:<id>}, {@code tool_kind_twice:<KIND>} or
     * {@code tool_needs:<name>:<KIND>}, which has the short name of the tool. When several apply they rank in that order,
     * and within one the first tool of the list is named.
     */
    public static Optional<String> refusal(ToolCatalog catalog, List<String> ids) {
        List<Tool> tools = new ArrayList<>();
        for (String id : ids) {
            Optional<Tool> tool = catalog.find(id);
            if (tool.isEmpty()) return Optional.of("tool_unknown:" + id);
            tools.add(tool.get());
        }
        Set<ToolKind> kinds = EnumSet.noneOf(ToolKind.class);
        for (Tool tool : tools) {
            if (!kinds.add(tool.kind())) return Optional.of("tool_kind_twice:" + tool.kind());
        }
        for (Tool tool : tools) {
            for (ToolKind need : tool.needs()) {
                if (!kinds.contains(need)) return Optional.of("tool_needs:" + tool.name() + ":" + need);
            }
        }
        return Optional.empty();
    }

    /**
     * The image for the list; no tools is the agent image. A refused list has no image. The exception does not say why:
     * a reason can repeat what a person typed, and an exception ends in a log. Ask {@link #refusal} for it.
     */
    public static CheckImage image(ToolCatalog catalog, List<String> ids) {
        // One copy, so that the image is made of the list that was checked.
        List<String> chosen = List.copyOf(ids);
        if (refusal(catalog, chosen).isPresent()) throw new IllegalArgumentException("This list of tools is refused");
        if (chosen.isEmpty()) return CheckImage.AGENT;
        List<ToolBlock> blocks = chosen.stream().map(id -> catalog.find(id).orElseThrow().block()).toList();
        return new CheckImage(catalog.base(), blocks);
    }
}
