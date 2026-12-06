package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.review.RuleFileHeader;
import dev.codespire.contract.scm.FilePatch;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The part of a change a separate review agent reads (review agents, spec §4): an agent with {@code paths} gets only
 * the patches whose new or old path its globs match, and only the rule files that select a path in that slice; a
 * built-in agent, or one without {@code paths}, gets the whole diff. Pure.
 */
public final class AgentDiffSlice {

    private AgentDiffSlice() {
    }

    /** The patches {@code agent} reads; {@code agent} null is a built-in agent, which reads every patch. */
    public static List<FilePatch> of(List<FilePatch> patches, RepoAgent agent) {
        if (agent == null || agent.paths().isEmpty()) {
            return patches;
        }
        return patches.stream().filter(patch -> agent.matchesAny(pathsOf(patch))).toList();
    }

    /** Every new and old path of {@code patches}, in order, each once. */
    public static Set<String> paths(List<FilePatch> patches) {
        Set<String> paths = new LinkedHashSet<>();
        for (FilePatch patch : patches) {
            paths.addAll(pathsOf(patch));
        }
        return paths;
    }

    /**
     * The context for a slice: every item that is not a {@link ContextItem#RULE} unchanged, and of the rules
     * {@code .codespire}, a rule file whose header could not be read (applied to every change, as everywhere), and each
     * file whose header selects a path in {@code slicePaths}.
     */
    public static List<ContextItem> rulesFor(List<ContextItem> context, Collection<String> slicePaths) {
        List<ContextItem> kept = new ArrayList<>(context.size());
        for (ContextItem item : context) {
            if (!ContextItem.RULE.equals(item.kind()) || appliesTo(item, slicePaths)) {
                kept.add(item);
            }
        }
        return kept;
    }

    private static boolean appliesTo(ContextItem rule, Collection<String> slicePaths) {
        if (RuleFile.MAIN.equals(rule.title())) {
            return true;
        }
        RuleFileHeader header = RuleFileHeader.parse(rule.body());
        return header.malformed() != null || header.matchesAny(slicePaths);
    }

    private static List<String> pathsOf(FilePatch patch) {
        List<String> paths = new ArrayList<>(2);
        if (patch.newPath() != null) {
            paths.add(patch.newPath());
        }
        if (patch.oldPath() != null && !patch.oldPath().equals(patch.newPath())) {
            paths.add(patch.oldPath());
        }
        return paths;
    }
}
