package dev.codespire.checktools;

import dev.codespire.contract.work.ToolBlock;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * One tool version a person can pick.
 *
 * @param name  the short name that the screens show, as "JDK 21": the version line that the id means, so it stays true after a rebuild
 * @param label the same with the full version, for the title of the choice
 * @param group the heading the picker shows it under
 * @param needs the kinds that must be in the same list
 * @param block the published layer that holds it
 * @param fault null, or one sentence the picker shows beside a version with a security fault
 */
public record Tool(String id, String name, String label, String group, ToolKind kind, Set<ToolKind> needs,
                   ToolBlock block, String fault) {

    public Tool {
        // In the order of the enum, so that the first unmet need is always the same one.
        EnumSet<ToolKind> copy = EnumSet.noneOf(ToolKind.class);
        if (needs != null) copy.addAll(needs);
        needs = Collections.unmodifiableSet(copy);
    }
}
