package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunResult.RunFailed;
import dev.codespire.contract.work.StepSummary;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckReportIT extends WorkReviewRecheckProofFixture {
    enum Fault {
        RESULT_TYPE, RESULT_RUN, WORKER_FAILURE, AGENT_FAILURE, OTHER_PUBLISHER_FAILURE, UNKNOWN_USAGE, PUBLICATION_ATTEMPT,
        PUSH_UNKNOWN, PUSHED, MANUAL_FIX_PUSHED, BEFORE_START, FACTS_MISSING, FACTS_DISAGREE,
        NO_SUMMARY, INCOMPLETE, DUPLICATE, OUT_OF_RANGE, NO_LEFT, OTHER_LEFT,
        EMPTY_LEFT, CHANGED_REASON, WRONG_KEY, WRONG_STATUS_KEY, WRONG_NUMBER, NONBLOCKING, WRONG_SEVERITY, FINDING_THREAD
    }

    @ParameterizedTest @EnumSource(Fault.class)
    void refusesCommand(Fault fault) throws Exception {
        beforeAdmission((id, failure) -> change(id, failure, fault));
    }

    @ParameterizedTest @EnumSource(Fault.class)
    void refusesReplacement(Fault fault) throws Exception {
        afterAdmission((id, failure) -> change(id, failure, fault));
    }

    private void change(String id, RunFailed failure, Fault fault) throws Exception {
        switch (fault) {
            case EMPTY_LEFT, CHANGED_REASON, WRONG_KEY, WRONG_STATUS_KEY, WRONG_NUMBER, NONBLOCKING, WRONG_SEVERITY, FINDING_THREAD ->
                    changeBatch(id, fault);
            case PUSH_UNKNOWN -> facts(failure, RunFailureFacts.NONE);
            case PUSHED -> facts(failure, failure.facts().withPushed(true));
            case MANUAL_FIX_PUSHED -> runs.apply(new RunFailed(queueManualFix(), "RESULT_UNPUBLISHABLE",
                    "TEST too large", false, null, List.of()).withFacts(RunFailureFacts.NONE.withPushed(true)));
            case BEFORE_START -> facts(failure, RunFailureFacts.BEFORE_START.withPushed(false));
            case FACTS_DISAGREE -> executeWith("UPDATE factory_run SET failure_facts=? WHERE run_id=?",
                    mapper.writeValueAsString(new RunFailureFacts("TEST-other", null, null, null, false)), failure.runId());
            case FACTS_MISSING -> execute("UPDATE factory_run SET failure_facts=NULL WHERE run_id=?", failure.runId());
            default -> result(failure.runId(), changedResult(failure, fault));
        }
    }

    // Keep both copies consistent to exercise the facts themselves, independently of the equality check.
    private void facts(RunFailed failure, RunFailureFacts facts) throws Exception {
        result(failure.runId(), failure.withFacts(facts));
        executeWith("UPDATE factory_run SET failure_facts=? WHERE run_id=?", mapper.writeValueAsString(facts), failure.runId());
    }

    private void result(String run, RunResult value) throws Exception {
        executeWith("UPDATE work_run_effect SET result_payload=? WHERE run_id=?", encrypted(value, "work-run-result:" + run), run);
    }

    private static RunResult changedResult(RunFailed failure, Fault fault) {
        String left = failure.stepSummary().deviations().getFirst();
        return switch (fault) {
            case RESULT_TYPE -> new RunResult.RunStarted(failure.runId(), "TEST-unit");
            case RESULT_RUN, WORKER_FAILURE, AGENT_FAILURE, OTHER_PUBLISHER_FAILURE -> copy(failure, fault);
            case UNKNOWN_USAGE -> failure.withUsage(null);
            case PUBLICATION_ATTEMPT -> failure.unpublished(UUID.randomUUID());
            case NO_SUMMARY -> failure.withStepSummary(null);
            case INCOMPLETE -> failure.withStepSummary(new StepSummary(List.of(), List.of(), List.of(left), true));
            case DUPLICATE -> failure.withStepSummary(summary(left, left));
            case OUT_OF_RANGE -> failure.withStepSummary(summary(left, "LEFT T3: TEST-other"));
            case NO_LEFT -> failure.withStepSummary(summary());
            case OTHER_LEFT -> failure.withStepSummary(summary("LEFT T1: TEST no location"));
            default -> throw new AssertionError(fault);
        };
    }

    private static RunFailed copy(RunFailed failure, Fault fault) {
        String run = fault == Fault.RESULT_RUN ? "TEST-other-run" : failure.runId();
        String cause = switch (fault) {
            case WORKER_FAILURE -> "WORKER_FAILED";
            case AGENT_FAILURE -> "AGENT_FAILED";
            default -> failure.cause();
        };
        String detail = fault == Fault.OTHER_PUBLISHER_FAILURE ? "TEST-other failure" : failure.detail();
        return new RunFailed(run, cause, detail, failure.retryable(), failure.tokenUsage(), failure.egress(), failure.payer())
                .withFacts(failure.facts()).withStepSummary(failure.stepSummary());
    }

    private static StepSummary summary(String... deviations) {
        return new StepSummary(List.of(), List.of(), List.of(deviations));
    }

    private void changeBatch(String id, Fault fault) throws Exception {
        WorkReviewFixRows.Batch batch = reviewFixes.list(id, store.load(id).generation()).getFirst();
        if (fault == Fault.EMPTY_LEFT || fault == Fault.CHANGED_REASON) {
            List<WorkReviewFixPrompt.Left> left = fault == Fault.EMPTY_LEFT ? List.of() : List.of(new WorkReviewFixPrompt.Left(2, "TEST-other reason"));
            executeWith("UPDATE work_review_fix SET left_targets=? WHERE fix_id=?",
                    encrypted(left, "work-review-fix-left:" + batch.id()), batch.id());
            return;
        }
        ArrayNode targets = mapper.valueToTree(batch.targets());
        ObjectNode target = (ObjectNode) targets.get(1);
        switch (fault) {
            case WRONG_KEY -> target.put("key", "TEST-finding");
            case WRONG_STATUS_KEY -> {
                ObjectNode status = mapper.valueToTree(WorkReviewFixPrompt.status(2, null));
                targets.set(1, status.put("key", "status:1"));
            }
            case WRONG_NUMBER -> target.put("number", 1);
            case NONBLOCKING -> target.put("blocking", false);
            case WRONG_SEVERITY -> target.put("severity", "TEST-other");
            case FINDING_THREAD -> target.put("threadRef", "TEST-thread");
            default -> throw new AssertionError(fault);
        }
        executeWith("UPDATE work_review_fix SET targets=? WHERE fix_id=?",
                encrypted(targets, "work-review-fix:" + batch.id()), batch.id());
    }
}
