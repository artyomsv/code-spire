package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import dev.codespire.encryption.EncryptionService;
import jakarta.inject.Inject;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkReviewRecheckProofFixture extends WorkReviewRecheckFixture {
    @Inject EncryptionService encryption;

    @FunctionalInterface
    interface Change {
        void apply(String id, RunResult.RunFailed failure) throws Exception;
    }

    void beforeAdmission(Change change) throws Exception {
        String id = delivered(61);
        change.apply(id, noCheckpoint(id));
        int revision = store.history(id).size();
        Evidence before = evidence(id);
        resumeReview(id).statusCode(409).body("reason", is("review_fix_already_made"));
        assertEquals(revision, store.history(id).size());
        unchanged(id, before);
    }

    void afterAdmission(Change change) throws Exception {
        String id = delivered(61);
        RunResult.RunFailed failure = noCheckpoint(id);
        resumeReview(id).statusCode(200);
        change.apply(id, failure);
        Evidence before = evidence(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_already_made", HEAD);
        unchanged(id, before);
    }

    private void unchanged(String id, Evidence before) throws Exception {
        dispatcher.drain();
        assertEquals(before, evidence(id));
        assertEquals(2, heldCommands.size());
    }

    // Compare after injecting the fault, including when the fault itself superseded a round.
    private record Evidence(long attempts, long effects, long rounds, long superseded) {}

    private Evidence evidence(String id) throws Exception {
        return new Evidence(count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", id),
                count("SELECT count(*) FROM work_run_effect WHERE work_item_id=?", id),
                count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?", id),
                count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
    }

    byte[] encrypted(Object value, String binding) throws Exception {
        return encryption.encrypt(mapper.writeValueAsBytes(value), binding);
    }
}
