package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.llm.HarnessRuleInputs;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The repository rule files on the harness path (review quality increments 4a and 4b). The prepare knows which rule
 * files were sent, cut or unreadable, and which sent ones are blocking; the finish does not load the context. So the
 * prepare persists the notes and the blocking names under their own claims, as {@link HarnessScope} persists the prior
 * head, and the finish puts the notes on the result and caps rule findings with the names. Only names and reasons are
 * stored, never a rule's text. A round an older worker prepared has neither, so its rule findings are capped as
 * non-blocking: the cap fails closed.
 */
final class HarnessRules {

    private static final String SEPARATOR = "\n";

    private final CommentIdempotencyStore idempotency;

    HarnessRules(CommentIdempotencyStore idempotency) {
        this.idempotency = idempotency;
    }

    static String rulesKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "rules#" + round;
    }

    static String inputsKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "inputs#" + round;
    }

    static String blockingKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "blocking#" + round;
    }

    /**
     * The repository agents sent to the round, as {@code name:true|false} lines (review agents, spec §1). A round an
     * older worker prepared has none, and then had no agent files either, so nothing is capped as an agent's.
     */
    static String agentsKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "agents#" + round;
    }

    /** Persists the notes, the blocking names and the agents once per round; an empty list stores nothing. */
    void remember(PrepareHarnessReview command, HarnessRuleInputs.Rules rules, List<String> inputNotes) {
        store(command, rulesKey(command.round()), rules.notes());
        store(command, inputsKey(command.round()), inputNotes);
        store(command, blockingKey(command.round()), rules.blocking().stream().sorted().toList());
        store(command, agentsKey(command.round()), rules.agents().entrySet().stream()
                .map(agent -> agent.getKey() + ":" + agent.getValue()).toList());
    }

    /** The parsed result with the round's rule notes, its rule findings (4b) and repository agents' findings capped. */
    ReviewResult applied(FinishHarnessReview command, ReviewResult result) {
        // Then a finding with no failure scenario is left out and counted (review quality increment 7a).
        return UnprovenFindings.dropped(capped(command, ruleNoted(command, result), agents(command)));
    }

    /**
     * The parsed result with the round's notes on inputs not read, its rule findings capped (4b) and the findings of
     * {@code agents} capped; no rule notes and no 7a. A harness agent run's finish stops here (review agents,
     * increment 3): its rule notes are its entry's own, since each entry has its own rules budget and the round's
     * claim keeps only the first entry's, and the merge applies 7a once.
     */
    ReviewResult capped(FinishHarnessReview command, ReviewResult result, Map<String, Boolean> agents) {
        ReviewResult ruled = RuleSeverityCap.apply(inputNoted(command, result),
                Set.copyOf(read(command, blockingKey(command.round()))));
        return AgentSeverityCap.apply(ruled, agents);
    }

    /** The agents the prepare stored for the round, each with whether it is blocking. */
    Map<String, Boolean> agents(FinishHarnessReview command) {
        Map<String, Boolean> agents = new LinkedHashMap<>();
        for (String line : read(command, agentsKey(command.round()))) {
            int colon = line.lastIndexOf(':');
            if (colon > 0) {
                agents.put(line.substring(0, colon), Boolean.parseBoolean(line.substring(colon + 1)));
            }
        }
        return agents;
    }

    /**
     * The result with the round's rule notes and its notes on inputs not read (6a); unchanged when there are none, or
     * an older worker prepared it.
     */
    ReviewResult noted(FinishHarnessReview command, ReviewResult result) {
        return inputNoted(command, ruleNoted(command, result));
    }

    /** The result with the round's rule notes, as the single run's prepare stored them. */
    private ReviewResult ruleNoted(FinishHarnessReview command, ReviewResult result) {
        List<String> notes = read(command, rulesKey(command.round()));
        return notes.isEmpty() ? result : result.withRuleNotes(notes);
    }

    private ReviewResult inputNoted(FinishHarnessReview command, ReviewResult result) {
        List<String> inputs = read(command, inputsKey(command.round()));
        return inputs.isEmpty() ? result : result.withInputNotes(inputs);
    }

    private void store(PrepareHarnessReview command, String key, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        switch (idempotency.claim(command.reviewId(), command.commit(), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted ignored -> { }
            case CommentIdempotencyStore.Claim.Post ignored -> idempotency.markPosted(command.reviewId(),
                    command.commit(), key, String.join(SEPARATOR, lines.stream().map(n -> n.replace('\n', ' ')).toList()));
        }
    }

    private List<String> read(FinishHarnessReview command, String key) {
        String stored = idempotency.postedFor(command.reviewId(), command.commit()).get(key);
        return stored == null || stored.isBlank() ? List.of() : List.of(stored.split(SEPARATOR));
    }
}
