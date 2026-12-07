package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.HarnessAgentEntry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What one harness agent run's prepare leaves for its finish (review agents, increment 3), and where its answer is
 * stored. Every key starts with {@link HarnessReviewWorker#CLAIM_PREFIX}, so {@code PostComments}' recovery skips them
 * and a Re-run deletes them with every other claim of the review. Only names, flags and notes are stored here, never a
 * rule's or an agent's text; the answer itself is stored encrypted by {@link HarnessAgentFinish}.
 */
final class HarnessAgentClaims {

    private static final String SEPARATOR = "\n";

    private final CommentIdempotencyStore idempotency;

    HarnessAgentClaims(CommentIdempotencyStore idempotency) {
        this.idempotency = idempotency;
    }

    /** The finished answer's key: {@code harness:agent:<name>#<round>}, or {@code harness:lead#<round>}. */
    static String keyOf(String agentOrNull, int round) {
        return agentOrNull == null || agentOrNull.isEmpty()
                ? HarnessReviewWorker.CLAIM_PREFIX + "lead#" + round
                : HarnessReviewWorker.CLAIM_PREFIX + "agent:" + agentOrNull + "#" + round;
    }

    /** The repository agents an entry's findings are capped as, {@code name:true|false} lines. */
    static String agentsKey(int round, HarnessAgentEntry entry) {
        return HarnessReviewWorker.CLAIM_PREFIX + "entry-agents#" + round + suffix(entry);
    }

    /** The entry's own summary lines: its rule and agent files not sent, and a path note. */
    static String notesKey(int round, HarnessAgentEntry entry) {
        return HarnessReviewWorker.CLAIM_PREFIX + "entry-notes#" + round + suffix(entry);
    }

    /** The lead run's verdicts on a re-review, encrypted, so a redelivered finish re-emits them. */
    static String verdictsKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "lead-verdicts#" + round;
    }

    /** Stored only for a lead with no combined group: it judges the prior findings and reports none. */
    static String judgeOnlyKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "judge-only#" + round;
    }

    private static String suffix(HarnessAgentEntry entry) {
        return entry.leadEntry() ? "" : "@" + entry.agent();
    }

    /** What the prepare stores for {@code entry}, once per round; an empty list stores nothing. */
    record Facts(Map<String, Boolean> capAgents, boolean judgeOnly, List<String> notes) {
    }

    void remember(Stored at, Facts facts) {
        store(at, agentsKey(at.round(), at.entry()), facts.capAgents().entrySet().stream()
                .map(agent -> agent.getKey() + ":" + agent.getValue()).toList());
        store(at, notesKey(at.round(), at.entry()), facts.notes());
        if (facts.judgeOnly()) {
            store(at, judgeOnlyKey(at.round()), List.of("true"));
        }
    }

    /** What the finish reads back for {@code entry}. */
    Facts read(Stored at) {
        Map<String, String> posted = idempotency.postedFor(at.reviewId(), at.commit());
        Map<String, Boolean> agents = new LinkedHashMap<>();
        for (String line : lines(posted.get(agentsKey(at.round(), at.entry())))) {
            int colon = line.lastIndexOf(':');
            if (colon > 0) {
                agents.put(line.substring(0, colon), Boolean.parseBoolean(line.substring(colon + 1)));
            }
        }
        boolean judgeOnly = at.entry().leadEntry() && posted.get(judgeOnlyKey(at.round())) != null;
        return new Facts(agents, judgeOnly, lines(posted.get(notesKey(at.round(), at.entry()))));
    }

    /** One entry of one review round on one head. */
    record Stored(String reviewId, String commit, int round, HarnessAgentEntry entry) {
    }

    private void store(Stored at, String key, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        switch (idempotency.claim(at.reviewId(), at.commit(), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted ignored -> { }
            case CommentIdempotencyStore.Claim.Post ignored -> idempotency.markPosted(at.reviewId(), at.commit(), key,
                    String.join(SEPARATOR, lines.stream().map(line -> line.replace('\n', ' ')).toList()));
        }
    }

    private static List<String> lines(String stored) {
        return stored == null || stored.isBlank() ? List.of() : List.of(stored.split(SEPARATOR));
    }
}
