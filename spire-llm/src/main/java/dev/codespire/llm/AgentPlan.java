package dev.codespire.llm;

import dev.codespire.contract.llm.AgentPrompts;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewRunBinding;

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
 * <p>On a harness the same table holds when the orchestrator can hold separate runs (review agents, increment 3);
 * otherwise every agent stays in the one run.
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

    /** Said once when a harness review asked for separate runs from an orchestrator that cannot hold them. */
    static final String HARNESS_NOTE = "This review's orchestrator cannot hold separate runs yet; every agent ran in "
            + "this one run.";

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
     * The plan for a harness review over its already capped context (review agents, increment 3): the API table when
     * the orchestrator can hold separate runs ({@code agents.separateRuns()}); otherwise, or with no settings (an older
     * orchestrator), every agent stays in the one run, with a note when the depth or an agent file asked for more.
     */
    public static AgentPlan forHarness(ReviewAgents agents, List<ContextItem> cappedContext) {
        if (agents != null && agents.separateRuns()) {
            return forApi(agents.depth(), cappedContext);
        }
        TreeMap<String, RepoAgent> repoAgents = repositoryAgents(cappedContext);
        boolean asked = agents != null && orDefault(agents.depth()) != ReviewDepth.ECONOMY
                || repoAgents.values().stream().anyMatch(agent -> SEPARATE.equals(agent.run()));
        return new AgentPlan(BUILT_IN_ORDER, List.copyOf(repoAgents.keySet()), List.of(),
                asked ? List.of(HARNESS_NOTE) : List.of());
    }

    /**
     * Whether a harness review of {@code kind} has a lead run (increment 3): the combined group when it has agents, or
     * the one reconcile of a re-review, which runs even when every agent runs separately (spec §7).
     */
    public boolean hasLead(ReviewRunBinding.Kind kind) {
        return hasCombined() || kind == ReviewRunBinding.Kind.RECONCILE;
    }

    /** A harness review's entries in dispatch order: {@code ""} for the lead first when it has one, then the agents. */
    public List<String> harnessEntries(ReviewRunBinding.Kind kind) {
        List<String> entries = new ArrayList<>();
        if (hasLead(kind)) {
            entries.add("");
        }
        entries.addAll(separate);
        return List.copyOf(entries);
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
