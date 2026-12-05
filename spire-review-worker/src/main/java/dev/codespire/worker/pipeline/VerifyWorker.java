package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand.VerifyFindings;
import dev.codespire.contract.event.IntegrationEvent.FindingsVerified;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.Diff;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.llm.PromptSize;
import dev.codespire.llm.VerifyParser;
import dev.codespire.llm.VerifyPrompt;
import dev.codespire.worker.adapters.WorkerLlmProvider;
import dev.codespire.worker.adapters.WorkerScmClients;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The verify call on the API path (review quality increment 7c, design §6). It re-fetches the diff by commit
 * (ADR-011), sends the MINOR or higher findings with their files' diff in one paid call, and drops each finding the
 * answer did not confirm, counting it on {@link ReviewResult#verifyDropped()}. It fails open: a diff it cannot read, a
 * failed call or an unreadable answer keeps every finding and adds an input note, so a review is never lost to its
 * own check. One claim per commit and run ({@link #verifyKey}) keeps a redelivered command from paying twice, and keeps
 * an earlier run's command, still queued when a Re-run cleared the claims, from filling the new run's slot.
 */
@ApplicationScoped
public class VerifyWorker {

    private static final Logger LOG = Logger.getLogger(VerifyWorker.class);

    /** The prefix of the verify call's idempotency slots; each holds the emitted event, so a redelivery re-emits it. */
    static final String VERIFY_KEY_PREFIX = "LLM:verify#";

    /** The slot of one run's verify call. */
    static String verifyKey(int run) {
        return VERIFY_KEY_PREFIX + run;
    }

    @Inject
    WorkerScmClients scm;

    @Inject
    WorkerLlmProvider llm;

    @Inject
    CommentIdempotencyStore idempotency;

    @Inject
    ResultsEmitter results;

    @Inject
    PromptLog promptLog;

    @Inject
    ObjectMapper mapper;

    /** The stored answer quotes findings, which may quote source: it is encrypted at rest (ADR-014). */
    @Inject
    EncryptionService encryption;

    public void verify(VerifyFindings command) {
        switch (idempotency.claim(command.reviewId(), command.commit(), verifyKey(command.run()))) {
            case CommentIdempotencyStore.Claim.AlreadyPosted already -> {
                FindingsVerified stored = read(already.postedRef(), aad(command));
                if (stored != null) {
                    LOG.infof("Re-emitting FindingsVerified for %s from the persisted outcome", command.reviewId());
                    results.emit(stored);
                }
                return;
            }
            case CommentIdempotencyStore.Claim.Post ignored -> { }
        }
        FindingsVerified verified = verified(command);
        if (verified == null) {
            return;
        }
        // Persist-then-emit, as the review call does: the mark makes the paid call unrepeatable.
        idempotency.markPosted(command.reviewId(), command.commit(), verifyKey(command.run()),
                write(verified, aad(command)));
        results.emit(verified);
    }

    /** The verified outcome; null when the commit is gone, as a superseded review's commands are abandoned. */
    private FindingsVerified verified(VerifyFindings command) {
        Diff diff;
        try {
            diff = scm.forCommand(command).diff().fetchDiff(command.repo(), command.prId(), command.commit());
        } catch (RuntimeException e) {
            Throwable cause = WorkerFailures.unwrap(e);
            if (WorkerFailures.isCommitGone(cause)) {
                LOG.infof("Abandoning VerifyFindings for %s: diff 404 — commit force-pushed away", command.reviewId());
                return null;
            }
            LOG.warnf(cause, "VerifyFindings could not read the diff for %s; posting the findings unverified",
                    command.reviewId());
            return unverified(command, "the diff could not be read", null);
        }
        VerifyPrompt.Built built = VerifyPrompt.build(command.result().findings(), diff.files());
        if (built == null) {
            return new FindingsVerified(command.reviewId(), command.prId(), command.commit(), command.run(), command.result(),
                    command.verdicts(), null);
        }
        Completion completion;
        try {
            // The client is built inside the fail-open guard too: a credential that cannot be unpacked must post the
            // review unverified, never leave it waiting for an answer that will not come.
            WorkerLlmProvider.LlmClient client = llm.forCommand(command);
            completion = PaidCalls.complete(promptLog.tap("verify", client.provider()), client.params(),
                    new PaidCalls.Call(built.prompt(), PromptSize.WITHIN_DEFAULT));
        } catch (RuntimeException e) {
            LOG.warnf(WorkerFailures.unwrap(e), "The verify call failed for %s; posting the findings unverified",
                    command.reviewId());
            return unverified(command, "the verify call failed", null);
        }
        Set<Integer> refuted = VerifyParser.refuted(completion.text(), built.checked().size());
        if (refuted == null) {
            return unverified(command, "the verify call's answer could not be read", completion);
        }
        return new FindingsVerified(command.reviewId(), command.prId(), command.commit(), command.run(),
                withoutRefuted(command.result(), built.checked(), refuted), command.verdicts(), completion.usage());
    }

    /** The result without the findings whose numbers were refuted, counting them on {@code verifyDropped}. */
    static ReviewResult withoutRefuted(ReviewResult result, List<Integer> checked, Set<Integer> refuted) {
        if (refuted.isEmpty()) {
            return result;
        }
        List<Integer> dropped = refuted.stream().map(n -> checked.get(n - 1)).toList();
        List<Finding> kept = new ArrayList<>();
        for (int i = 0; i < result.findings().size(); i++) {
            if (!dropped.contains(i)) {
                kept.add(result.findings().get(i));
            }
        }
        return result.withFindings(kept).withVerifyDropped(result.verifyDropped() + dropped.size());
    }

    private static FindingsVerified unverified(VerifyFindings command, String reason, Completion paid) {
        List<String> notes = new ArrayList<>(command.result().inputNotes());
        notes.add("The findings were not verified: " + reason + ".");
        return new FindingsVerified(command.reviewId(), command.prId(), command.commit(), command.run(),
                command.result().withInputNotes(notes), command.verdicts(), paid == null ? null : paid.usage());
    }

    /** Bound to the review, the commit and the run's slot, so a stored answer cannot be replayed under another. */
    private static String aad(VerifyFindings command) {
        return command.reviewId() + "|" + command.commit() + "|" + verifyKey(command.run());
    }

    private String write(FindingsVerified event, String aad) {
        try {
            return encryption.encryptString(mapper.writeValueAsString(event), aad);
        } catch (JsonProcessingException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * The stored answer, or null when it cannot be read; the redelivery then emits nothing, and the orchestrator's
     * deadline posts the review unverified.
     */
    private FindingsVerified read(String payload, String aad) {
        if (payload == null) {
            return null;
        }
        try {
            return mapper.readValue(encryption.decryptString(payload, aad), FindingsVerified.class);
        } catch (JsonProcessingException | RuntimeException e) {
            LOG.warnf("The stored verify answer of %s could not be read; nothing is re-emitted", aad);
            return null;
        }
    }
}
