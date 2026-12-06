package dev.codespire.llm;

import dev.codespire.contract.llm.AgentPrompts;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.review.ReviewDepth;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * Which review agents run together in the combined call and which run separately (review agents, increment 2,
 * Decision 2). Deterministic in (depth, path, capped context), so every agent command can recompute it and refuse
 * an entry it does not hold. Pure.
 *
 * <pre>
 * | Depth    | built-ins       | repo agent, no run: | run: separate | run: combined |
 * | Economy  | combined        | combined            | separate      | combined      |
 * | Standard | combined        | separate            | separate      | combined      |
 * | Thorough | separate (each) | separate            | separate      | combined      |
 * </pre>
 *
 * <p>On a harness every agent stays combined: separate harness runs are increment 3.
 *
 * @param combinedBuiltIns   the built-in agents in the combined call, in {@link #BUILT_IN_ORDER}
 * @param combinedRepoAgents the repository agents in the combined call, by name
 * @param separate           the agents that run alone: built-ins in {@link #BUILT_IN_ORDER}, then repository agents by
 *                           name
 * @param notes              the summary's lines on the plan
 */
public record AgentPlan(List<String> combinedBuiltIns, List<String> combinedRepoAgents, List<String> separate,
                        List<String> notes) {

    /** The built-in agents, in the order they run and are listed. */
    public static final List<String> BUILT_IN_ORDER = AgentPrompts.BUILT_IN_ORDER;

    /** Said once when a harness repository asked for something only the API path gives yet. */
    static final String HARNESS_NOTE = "This repository reviews on a harness, where separate runs are not built yet; "
            + "every agent ran in this one run.";

    private static final String SEPARATE = "separate";
    private static final String COMBINED = "combined";

    public AgentPlan {
        combinedBuiltIns = List.copyOf(combinedBuiltIns);
        combinedRepoAgents = List.copyOf(combinedRepoAgents);
        separate = List.copyOf(separate);
        notes = List.copyOf(notes);
    }

    /** The plan for an API review over its already capped context: the depth table above. */
    public static AgentPlan forApi(ReviewDepth depth, List<ContextItem> cappedContext) {
        ReviewDepth effective = orDefault(depth);
        TreeMap<String, RepoAgent> agents = repositoryAgents(cappedContext);
        boolean builtInsApart = effective == ReviewDepth.THOROUGH;
        String unsetRun = effective == ReviewDepth.ECONOMY ? COMBINED : SEPARATE;
        List<String> separate = new ArrayList<>(builtInsApart ? BUILT_IN_ORDER : List.of());
        List<String> combinedAgents = new ArrayList<>();
        for (RepoAgent agent : agents.values()) {
            (SEPARATE.equals(agent.runOr(unsetRun)) ? separate : combinedAgents).add(agent.name());
        }
        return new AgentPlan(builtInsApart ? List.of() : BUILT_IN_ORDER, combinedAgents, separate, List.of());
    }

    /** True when any agent runs alone, so the review fans out. */
    public boolean fansOut() {
        return !separate.isEmpty();
    }

    /** True when the combined call has any agent in it. */
    public boolean hasCombined() {
        return !combinedBuiltIns.isEmpty() || !combinedRepoAgents.isEmpty();
    }

    /** Whether this plan runs {@code agent} alone; null means the combined group, planned when it is not empty. */
    public boolean plans(String agent) {
        return agent == null ? hasCombined() : separate.contains(agent);
    }

    /**
     * The plan for a harness review over its already capped context: every agent stays in the one run until separate
     * harness runs are built (increment 3), with a note when the depth or an agent file asked for more.
     */
    public static AgentPlan forHarness(ReviewDepth depth, List<ContextItem> cappedContext) {
        TreeMap<String, RepoAgent> agents = repositoryAgents(cappedContext);
        boolean asked = orDefault(depth) != ReviewDepth.ECONOMY
                || agents.values().stream().anyMatch(agent -> SEPARATE.equals(agent.run()));
        return new AgentPlan(BUILT_IN_ORDER, List.copyOf(agents.keySet()), List.of(),
                asked ? List.of(HARNESS_NOTE) : List.of());
    }

    private static ReviewDepth orDefault(ReviewDepth depth) {
        return depth == null ? ReviewDepth.DEFAULT : depth;
    }

    /**
     * The valid repository agents by name; of a name given twice the first is kept, as {@link AgentSelection} keeps it
     * (the worker already skips both files of a duplicate name, so this is a backstop).
     */
    private static TreeMap<String, RepoAgent> repositoryAgents(List<ContextItem> context) {
        TreeMap<String, RepoAgent> agents = new TreeMap<>();
        for (ContextItem item : context) {
            if (!ContextItem.AGENT.equals(item.kind())) {
                continue;
            }
            RepoAgent agent = RepoAgent.parse(item.title(), item.body());
            if (agent.malformed() == null) {
                agents.putIfAbsent(agent.name(), agent);
            }
        }
        return agents;
    }
}
