package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.llm.FindingsParser;
import org.jboss.logging.Logger;

import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Finishes one harness agent run's answer (review agents, increment 3, Decision 8). The answer is parsed with the API
 * path's parser and the self-check's count kept (7b ran inside the run); a separate agent's findings are tagged with
 * its name in code before the caps, so the cap reads a tag the model never wrote; then the rule and agent caps. No 7a
 * and no scope bound: the merge applies both once, to every agent's answer together. The answer is stored encrypted
 * under the entry's claim, in the agent lane's format, so {@link MergeWorker} reads both lanes alike; the lead run's
 * verdicts beside it. A redelivered finish re-emits from what was stored and parses nothing.
 */
final class HarnessAgentFinish {

    /** An answer over the artifact cap: charged by the run plane, never posted. */
    static final String OVER_CAP = "its answer was over the size cap";

    /** A permanent fault while finishing, or a stored answer that cannot be read. */
    static final String NOT_FINISHED = "the answer could not be finished";

    private static final Logger LOG = Logger.getLogger(HarnessAgentFinish.class);

    private static final TypeReference<List<FindingVerdict>> VERDICTS = new TypeReference<>() {
    };

    private final HarnessReviewWorker worker;

    HarnessAgentFinish(HarnessReviewWorker worker) {
        this.worker = worker;
    }

    /** The entry's failure, with no findings, no usage (the run plane charged the run) and no retry. */
    static AgentReviewGenerated failed(FinishHarnessReview command, String reason) {
        return new AgentReviewGenerated(command.reviewId(), command.prId(), command.commit(), command.round(),
                command.entry().agent(), 0, 0, null, reason, false);
    }

    void finish(FinishHarnessReview command) {
        String key = HarnessAgentClaims.keyOf(command.entry().agent(), command.round());
        switch (worker.idempotency.claim(command.reviewId(), command.commit(), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted already -> {
                LOG.infof("Re-emitting the harness agent answer %s of %s from its stored answer", key,
                        command.reviewId());
                worker.results.emit(reEmitted(command, already.postedRef()));
                return;
            }
            case CommentIdempotencyStore.Claim.Post ignored -> { }
        }
        if (command.answerText() == null) {
            worker.results.emit(failed(command, OVER_CAP));
            return;
        }
        ReviewResult result = answer(command);
        List<FindingVerdict> verdicts = judges(command) ? worker.verdicts(command) : List.of();
        if (!verdicts.isEmpty()) {
            store(command, HarnessAgentClaims.verdictsKey(command.round()), write(verdicts, command));
        }
        worker.idempotency.markPosted(command.reviewId(), command.commit(), key,
                worker.agentReviews.write(result, AgentReviewWorker.aad(command.reviewId(), command.commit(), key)));
        worker.results.emit(answered(command, result, verdicts));
    }

    /** Parsed, tagged in code for a separate agent, capped, with the entry's own notes; a judge-only lead keeps none. */
    private ReviewResult answer(FinishHarnessReview command) {
        HarnessAgentEntry entry = command.entry();
        HarnessAgentClaims.Facts facts = new HarnessAgentClaims(worker.idempotency).read(new HarnessAgentClaims.Stored(
                command.reviewId(), command.commit(), command.round(), entry));
        ReviewResult parsed = FindingsParser.parse(new Completion(command.answerText(), command.usage(), false))
                .withVerifyDropped(FindingsParser.verifyDropped(command.answerText()));
        ReviewResult tagged = entry.leadEntry() ? parsed : parsed.withFindings(tagged(parsed, entry.agent()));
        ReviewResult capped = UnprovenFindings.dropped(new HarnessRules(worker.idempotency).capped(command, tagged, facts.capAgents()));
        ReviewResult kept = facts.judgeOnly() ? capped.withFindings(List.of()) : capped;
        if (facts.notes().isEmpty()) {
            return kept;
        }
        List<String> notes = new ArrayList<>(kept.ruleNotes() == null ? List.of() : kept.ruleNotes());
        notes.addAll(facts.notes());
        return kept.withRuleNotes(notes);
    }

    private static List<Finding> tagged(ReviewResult parsed, String agent) {
        return parsed.findings() == null ? List.of()
                : parsed.findings().stream().map(finding -> finding.withAgent(agent)).toList();
    }

    /** Only the lead run of a re-review judges the prior findings. */
    private static boolean judges(FinishHarnessReview command) {
        return command.entry().leadEntry() && command.kind() == ReviewRunBinding.Kind.RECONCILE;
    }

    private static AgentReviewGenerated answered(FinishHarnessReview command, ReviewResult result,
                                                 List<FindingVerdict> verdicts) {
        int findings = result.findings() == null ? 0 : result.findings().size();
        return new AgentReviewGenerated(command.reviewId(), command.prId(), command.commit(), command.round(),
                command.entry().agent(), 0, findings, null, null, false).withVerdicts(verdicts);
    }

    /** The first outcome again, from the stored answer and verdicts; one that cannot be read is a failed entry. */
    private AgentReviewGenerated reEmitted(FinishHarnessReview command, String stored) {
        String key = HarnessAgentClaims.keyOf(command.entry().agent(), command.round());
        ReviewResult result = worker.agentReviews.read(stored,
                AgentReviewWorker.aad(command.reviewId(), command.commit(), key));
        if (result == null) {
            return failed(command, NOT_FINISHED);
        }
        return answered(command, result, judges(command) ? storedVerdicts(command) : List.of());
    }

    private List<FindingVerdict> storedVerdicts(FinishHarnessReview command) {
        String key = HarnessAgentClaims.verdictsKey(command.round());
        String stored = worker.idempotency.postedFor(command.reviewId(), command.commit()).get(key);
        if (stored == null) {
            return List.of();
        }
        try {
            return worker.mapper.readValue(worker.agentReviews.encryption.decryptString(stored,
                    AgentReviewWorker.aad(command.reviewId(), command.commit(), key)), VERDICTS);
        } catch (JsonProcessingException e) {
            // No cause: a parse error is an IOException, which would read as retryable, and a re-read fails alike.
            throw new IllegalStateException("the stored verdicts of the lead run are unreadable");
        }
    }

    /** The verdicts quote what the run wrote about prior findings, so they are encrypted as the answer is. */
    private String write(List<FindingVerdict> verdicts, FinishHarnessReview command) {
        String key = HarnessAgentClaims.verdictsKey(command.round());
        try {
            return worker.agentReviews.encryption.encryptString(worker.mapper.writeValueAsString(verdicts),
                    AgentReviewWorker.aad(command.reviewId(), command.commit(), key));
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void store(FinishHarnessReview command, String key, String value) {
        switch (worker.idempotency.claim(command.reviewId(), command.commit(), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted ignored -> { }
            case CommentIdempotencyStore.Claim.Post ignored ->
                    worker.idempotency.markPosted(command.reviewId(), command.commit(), key, value);
        }
    }
}
