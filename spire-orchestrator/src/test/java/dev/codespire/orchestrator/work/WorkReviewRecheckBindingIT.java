package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckBindingIT extends WorkReviewRecheckProofFixture {
    enum Fault {
        LATER_ROUND, SUPERSEDED, FINDINGS, CONFLICT, WRONG_REASON, REVIEW, PR, HEAD, GENERATION,
        CLAIM_RUN, CLAIM_PHASE, CLAIM_STATE, CLAIM_ATTEMPT, CLAIM_REPOSITORY, REVIEW_ATTEMPT, BUILD_ATTEMPT, RUN_ATTEMPT, PREPARATION,
        BRANCH, BASE_COMMIT, UNSENT, UNPROCESSED, ABSENT_RESULT, UNREADABLE_RESULT, CAUSE, DETAIL,
        READY_PAYLOAD, READY_PROCESSED, READY_TIME, CHECKPOINT, HOLD, FIXED_HEAD, DELIVERY, PULL_REQUEST,
        TARGET_COUNT, MISSING_LEFT, UNREADABLE_LEFT, UNREADABLE_TARGETS
    }

    @ParameterizedTest @EnumSource(Fault.class)
    void refusesCommand(Fault fault) throws Exception {
        beforeAdmission((id, failure) -> change(id, failure.runId(), fault));
    }

    @ParameterizedTest @EnumSource(Fault.class)
    void refusesReplacement(Fault fault) throws Exception {
        afterAdmission((id, failure) -> change(id, failure.runId(), fault));
    }

    private void change(String id, String run, Fault fault) throws Exception {
        switch (fault) {
            case CLAIM_RUN, CLAIM_PHASE, CLAIM_STATE, CLAIM_ATTEMPT, CLAIM_REPOSITORY -> claim(id, fault);
            case REVIEW_ATTEMPT -> execute("""
                    UPDATE work_phase_attempt SET state='superseded'
                     WHERE id=(SELECT fix_id FROM work_review_fix WHERE work_item_id=?)
                    """, id);
            case BUILD_ATTEMPT -> execute("""
                    UPDATE work_phase_attempt SET state='superseded'
                     WHERE id=(SELECT attempt_id FROM work_run_effect WHERE run_id=?)
                    """, run);
            case LATER_ROUND -> laterRound(id);
            case HOLD -> execute("""
                    INSERT INTO work_run_hold_outbox(run_id,work_item_id,generation,build_attempt_id,preparation_binding)
                    SELECT run_id,work_item_id,generation,attempt_id,preparation_binding FROM work_run_effect WHERE run_id=?
                    """, run);
            case DELIVERY -> execute("""
                    INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state)
                    SELECT attempt_id,work_item_id,generation,run_id,'refused' FROM work_run_effect WHERE run_id=?
                    """, run);
            default -> changeRow(id, run, fault);
        }
    }

    private void laterRound(String id) throws Exception {
        UUID later = UUID.randomUUID();
        WorkReviewFixRows.Batch original = reviewFixes.list(id, store.load(id).generation()).getFirst();
        executeWith("""
                INSERT INTO work_review_fix(fix_id,work_item_id,generation,pr_number,review_id,reviewed_head,
                                            state,target_count,targets,target_kind,created_at)
                SELECT ?,work_item_id,generation,pr_number,review_id,?,'ended',target_count,?,target_kind,created_at+interval '1 minute'
                  FROM work_review_fix WHERE work_item_id=?
                """, later, SECOND, encrypted(original.targets(), "work-review-fix:" + later), id);
    }

    private void claim(String id, Fault fault) throws Exception {
        EventEnvelope event = store.history(id).reversed().stream()
                .filter(e -> "BUILD_DISPATCH_CLAIMED".equals(((WorkItemEvent) e.payload()).milestone()))
                .findFirst().orElseThrow();
        ObjectNode payload = mapper.valueToTree(event.payload());
        switch (fault) {
            case CLAIM_RUN -> ((ObjectNode) payload.get("control")).put("runId", "TEST-other-run");
            case CLAIM_ATTEMPT -> ((ObjectNode) payload.get("progress")).put("attemptId", UUID.randomUUID().toString());
            case CLAIM_REPOSITORY -> payload.put("repositoryId", UUID.randomUUID().toString());
            case CLAIM_PHASE -> ((ObjectNode) payload.get("progress")).put("attemptPhase", "review");
            case CLAIM_STATE -> ((ObjectNode) payload.get("progress")).put("attemptState", "completed");
            default -> throw new AssertionError(fault);
        }
        executeWith("UPDATE event_log SET payload=? WHERE stream_id=? AND sequence=?", encrypted(payload, id), id, event.sequence());
    }

    private void changeRow(String id, String run, Fault fault) throws Exception {
        switch (fault) {
            case SUPERSEDED -> execute("UPDATE work_review_fix SET superseded=true WHERE work_item_id=?", id);
            case FINDINGS -> execute("UPDATE work_review_fix SET target_kind='findings' WHERE work_item_id=?", id);
            case CONFLICT -> executeWith("""
                    UPDATE work_review_fix SET base_branch='TEST-main',base_tip=?,repairs_conflict=true WHERE work_item_id=?
                    """, SECOND, id);
            case WRONG_REASON -> execute("UPDATE work_review_fix SET reason='review_fix_run_failed' WHERE work_item_id=?", id);
            case REVIEW -> execute("UPDATE work_review_fix SET review_id='TEST-other' WHERE work_item_id=?", id);
            case PR -> execute("UPDATE work_review_fix SET pr_number=pr_number+1 WHERE work_item_id=?", id);
            case HEAD -> executeWith("UPDATE work_review_fix SET reviewed_head=? WHERE work_item_id=?", SECOND, id);
            case GENERATION -> execute("UPDATE work_review_fix SET generation=generation+1 WHERE work_item_id=?", id);
            case FIXED_HEAD -> executeWith("UPDATE work_review_fix SET fixed_head=? WHERE work_item_id=?", FIXED, id);
            case TARGET_COUNT -> execute("UPDATE work_review_fix SET target_count=target_count+1 WHERE work_item_id=?", id);
            case MISSING_LEFT -> execute("UPDATE work_review_fix SET left_targets=NULL WHERE work_item_id=?", id);
            case UNREADABLE_LEFT -> execute("UPDATE work_review_fix SET left_targets=targets WHERE work_item_id=?", id);
            case UNREADABLE_TARGETS -> execute("UPDATE work_review_fix SET targets=left_targets WHERE work_item_id=?", id);
            default -> changeRun(run, fault);
        }
    }

    private void changeRun(String run, Fault fault) throws Exception {
        switch (fault) {
            case RUN_ATTEMPT -> execute("UPDATE factory_run SET work_phase_attempt_id=NULL WHERE run_id=?", run);
            case PREPARATION -> execute("UPDATE work_run_effect SET preparation_binding=repeat('a',64) WHERE run_id=?", run);
            case BRANCH -> execute("UPDATE factory_run SET branch='TEST-other' WHERE run_id=?", run);
            case BASE_COMMIT -> executeWith("UPDATE factory_run SET base_commit=? WHERE run_id=?", SECOND, run);
            case UNSENT -> execute("UPDATE work_run_effect SET state='refused' WHERE run_id=?", run);
            case UNPROCESSED -> execute("UPDATE work_run_effect SET result_processed=false WHERE run_id=?", run);
            case ABSENT_RESULT -> execute("UPDATE work_run_effect SET result_payload=NULL WHERE run_id=?", run);
            case UNREADABLE_RESULT -> execute("UPDATE work_run_effect SET result_payload=decode('00','hex') WHERE run_id=?", run);
            case CAUSE -> execute("UPDATE factory_run SET failure_cause='UNCLASSIFIED' WHERE run_id=?", run);
            case DETAIL -> execute("UPDATE factory_run SET failure_detail='TEST-other' WHERE run_id=?", run);
            case READY_PAYLOAD -> execute("UPDATE work_run_effect SET ready_payload=result_payload WHERE run_id=?", run);
            case READY_PROCESSED -> execute("UPDATE work_run_effect SET ready_processed=true WHERE run_id=?", run);
            case READY_TIME -> execute("UPDATE factory_run SET work_ready_at=now() WHERE run_id=?", run);
            case CHECKPOINT -> executeWith("UPDATE factory_run SET checkpoint_head=? WHERE run_id=?", FIXED, run);
            case PULL_REQUEST -> execute("UPDATE factory_run SET pr_number=901,pr_url='TEST-url' WHERE run_id=?", run);
            default -> throw new AssertionError(fault);
        }
    }
}
