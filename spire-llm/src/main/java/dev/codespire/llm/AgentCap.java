package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.RepoAgent;

import java.util.ArrayList;
import java.util.List;

/**
 * Max repository agents per review (Settings → General), applied once in the worker before any prompt or input file
 * is built, so the API prompt, the harness input files and the agent plan all see the same agents (review agents,
 * increment 2, Decision 1). Agents over the cap are dropped in the order given, which is name order, and named in the
 * summary as a rule file that was not delivered is. Pure.
 */
public final class AgentCap {

    private AgentCap() {
    }

    /**
     * The context with each valid {@link ContextItem#AGENT} item after the first {@code maxRepoAgents} replaced by a
     * {@link ContextItem#RULE_NOT_DELIVERED} item that names it; an agent that cannot be read takes no place. Every
     * other item is untouched, and the same list is returned when nothing is dropped.
     */
    public static List<ContextItem> apply(List<ContextItem> context, int maxRepoAgents) {
        List<ContextItem> capped = new ArrayList<>(context.size());
        int running = 0;
        boolean dropped = false;
        for (ContextItem item : context) {
            if (!isValidAgent(item)) {
                capped.add(item);
            } else if (running < maxRepoAgents + 1) {
                running++;
                capped.add(item);
            } else {
                dropped = true;
                capped.add(new ContextItem(ContextItem.RULE_NOT_DELIVERED, item.title(), overCap(maxRepoAgents), null));
            }
        }
        return dropped ? List.copyOf(capped) : context;
    }

    /** The note on an agent over the cap. */
    static String overCap(int maxRepoAgents) {
        return "not run: at most " + maxRepoAgents + " repository agents run in one review";
    }

    private static boolean isValidAgent(ContextItem item) {
        return ContextItem.AGENT.equals(item.kind()) && RepoAgent.parse(item.title(), item.body()).malformed() == null;
    }
}
