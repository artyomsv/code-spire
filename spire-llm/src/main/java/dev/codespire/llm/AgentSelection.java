package dev.codespire.llm;

import dev.codespire.contract.llm.AgentPrompt;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.RepoAgent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The repository agents one review runs, read from its {@link ContextItem#AGENT} items, which the worker already
 * selected and validated (review agents, spec §1). Increment 1 reviews in Economy only: every agent runs in the one
 * call or run, on the review model. Pure.
 *
 * @param prompts  each agent's name and instructions, in the worker's order
 * @param blocking each agent's name and whether its findings may be MAJOR, for the agent severity cap
 * @param notes    the summary's lines on the agents: which ran, and which asked for a run this depth does not give
 */
public record AgentSelection(List<AgentPrompt> prompts, Map<String, Boolean> blocking, List<String> notes) {

    public AgentSelection {
        prompts = List.copyOf(prompts);
        blocking = Collections.unmodifiableMap(new LinkedHashMap<>(blocking));
        notes = List.copyOf(notes);
    }

    public static AgentSelection of(List<ContextItem> context) {
        List<AgentPrompt> prompts = new ArrayList<>();
        Map<String, Boolean> blocking = new LinkedHashMap<>();
        List<String> overrides = new ArrayList<>();
        for (ContextItem item : context) {
            if (!ContextItem.AGENT.equals(item.kind())) {
                continue;
            }
            RepoAgent agent = RepoAgent.parse(item.title(), item.body());
            if (agent.malformed() != null || blocking.containsKey(agent.name())) {
                continue;
            }
            prompts.add(new AgentPrompt(agent.name(), agent.body()));
            blocking.put(agent.name(), agent.blocking());
            if (!agent.run().equals("combined") || !agent.model().equals("strong")) {
                overrides.add(RuleSelection.code(item.title()) + " asks to run separately or on the cheap model; "
                        + "this repository reviews in Economy, so it ran in the combined call on the review model.");
            }
        }
        List<String> notes = new ArrayList<>();
        if (!prompts.isEmpty()) {
            notes.add("Repository agents applied: " + String.join(", ",
                    prompts.stream().map(p -> RuleSelection.code(p.name())).toList()) + ".");
        }
        notes.addAll(overrides);
        return new AgentSelection(prompts, blocking, notes);
    }
}
