package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.worksource.WorkTicket;
import java.io.IOException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import io.quarkus.narayana.jta.QuarkusTransaction;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

import static dev.codespire.orchestrator.work.WorkItemTransitions.*;

/** A phase result and a recheck share the same locked continuation and restart checks. */
@ApplicationScoped
class WorkPhaseProgression {
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject DataSource dataSource;
    @Inject WorkClock clock;
    @Inject WorkLandReads forge;
    @Inject WorkPublicationRecheck publicationRecheck;
    @Inject WorkVerifyNotPassed notPassed;
    /** Called by a bound integration result, never exposed as a dashboard success switch. */
    public Outcome complete(String id,PhaseResult result) {
        WorkItemEvent item=transitions.require(id);
        if (WorkItemStop.byOperator(item)) return new Outcome(409,"item_not_active",item);
        return advance(new Command(id, -1, transitions.observe(item), Objects.requireNonNull(result),
                new WorkRestart.Request(null, WorkRestart.Mode.RECHECK, null, null)));
    }

    /**
     * Called only by the verify result consumer (M4). PASSED completes verify; any other outcome opens the
     * result gate, except an item with no check commands under verify {@code auto}, which goes on unverified with
     * nobody asked ({@link WorkVerifyNotPassed}). The evidence is this execution verified by that result, so a result
     * for another run or head is refused as phase_evidence_mismatch.
     */
    public Outcome verified(String id,dev.codespire.contract.event.RunVerification.RunWorkVerified result) {
        WorkItemEvent item=transitions.require(id);WorkVerification verification=result.verification();
        // A restart supersedes the check and drops its build, and the progress keeps its id until the next attempt.
        boolean superseded = !verification.attemptId().equals(item.progress().attemptId())
                || "superseded".equals(item.progress().attemptState());
        WorkItemEvent bound = superseded ? facts(store.history(id)).stream()
                .filter(event -> "PHASE_STARTED".equals(event.milestone()) && "verify".equals(event.phase())
                        && verification.attemptId().equals(event.progress().attemptId()))
                .findFirst().orElse(null) : item;
        WorkExecution execution = bound == null ? null : bound.progress().execution();
        if(execution==null || !result.work().equals(execution.build()) || !execution.runId().equals(result.runId()) || !execution.head().equals(verification.head()))
            return new Outcome(409,"phase_evidence_mismatch",item);
        // Passed vouches for the approved checks only: the commands that ran must be the bound ones, in order.
        if(verification.passed() && (bound.preparation()==null || !verification.checks().stream().map(WorkVerification.CheckResult::command).toList()
                .equals(bound.preparation().verifyCommands())))
            return new Outcome(409,"phase_evidence_mismatch",item);
        // Verify time counts toward the item's wall clock (spec §3.4), so a long verify shortens what a retry may use.
        long wallSeconds=(verification.checks().stream().mapToLong(WorkVerification.CheckResult::wallMillis).sum()+999)/1000;
        PhaseResult phaseResult=new PhaseResult(verification.attemptId(),verification.passed(),wallSeconds,0,0,true,execution.verified(verification));
        if (superseded) return recordLateResult(id, phaseResult);
        Outcome outcome=complete(id,phaseResult);
        // A verify that finished after a hand merge or a close still ran (A6): its time is the item's, not a failure.
        if(outcome.status()==409 && Set.of("item_not_active","attempt_changed").contains(outcome.reason()))return recordLateResult(id,phaseResult);
        return outcome;
    }

    /**
     * A stopped or superseded build, or a verify that finished after the item landed or stopped, still bought usage.
     * Account it once without authorizing a phase.
     */
    Outcome recordLateResult(String id,PhaseResult result) {
        return QuarkusTransaction.requiringNew().call(()->{
            try(Connection c=dataSource.getConnection()) {
                lockItem(c,id);var history=store.history(id);var item=(WorkItemEvent)history.getLast().payload();
                String key="late-build-result:"+result.attemptId();
                if(history.stream().anyMatch(event->key.equals(event.correlationId())))return new Outcome(200,"late_result_already_accounted",item);
                String phase;
                try(PreparedStatement ps=c.prepareStatement("""
                        SELECT a.state,a.phase FROM work_phase_attempt a WHERE a.id=? AND a.work_item_id=?
                          AND (a.phase='build' AND EXISTS (SELECT 1 FROM work_run_effect b WHERE b.attempt_id=a.id)
                            OR a.phase='verify' AND EXISTS (SELECT 1 FROM work_verify_effect v WHERE v.attempt_id=a.id))
                        """)) {
                    ps.setObject(1,result.attemptId());ps.setString(2,id);try(ResultSet rs=ps.executeQuery()) {
                        if(!rs.next())return new Outcome(409,"build_attempt_missing",item);
                        if("completed".equals(rs.getString(1)))return new Outcome(200,"result_already_applied",item);
                        phase=rs.getString(2);
                    }
                }
                if("active".equals(item.workflowStatus()) && Objects.equals(result.attemptId(),item.progress().attemptId()))
                    return new Outcome(409,"build_attempt_active",item);
                WorkProgress progress=item.progress().account(result.wallSeconds(),result.costMillicents(),result.calls());
                if(!result.usageKnown())progress=progress.unknownUsage();
                var next=state(item,item.workflowStatus(),item.reason(),"verify".equals(phase)?"LATE_VERIFY_RESULT":"LATE_BUILD_RESULT",item.gate(),progress);
                store.appendDecision(c,history,next,key);
                return new Outcome(200,"late_result_accounted",next);
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
            catch(java.io.IOException failure){throw new IllegalStateException("Cannot account late build result",failure);}
        });
    }

    record Command(String id, long expected, Observation observed, PhaseResult result, WorkRestart.Request request) {
        boolean readmit() { return request.mode() != WorkRestart.Mode.RECHECK; }
        boolean regenerate() { return request.mode() == WorkRestart.Mode.REGENERATE; }
    }

    private record Step(List<EventEnvelope> history, WorkItemEvent next, Command command, boolean unchanged) {}

    Outcome advance(Command command) {
        var seen = command.request().item();
        var observed = command.observed();
        String id = command.id();
        boolean unchanged = !command.readmit() && command.expected() > 0 && seen != null && "review_fix_stopped".equals(seen.reason())
                && WorkPublicationRecheck.unchanged(WorkReviewRecheckHistory.last(
                        WorkReviewRecheckHistory.handed(store.history(id))), observed, forge);
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (!transitions.current(c, observed)) return new Outcome(503, "authority_changed_during_read", transitions.require(id));
                lockItem(c, id);
                var history = store.history(id);
                WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
                var refused = refusal(c, command, history);
                if (refused != null) return refused;
                var selection = transitions.select(observed, command.readmit() ? null : item);
                var next = item.decision(observed.policy().revision(), authority(observed.source()), selection, item.phase(),
                        item.workflowStatus(), item.reason(), "POLICY_CHECKED", item.gate(), item.progress());
                var step = new Step(history, next, command, unchanged);
                if (command.readmit()) return readmit(c, step);
                return command.result() == null ? enter(c, step, entryMode(history)) : applyResult(c, step);
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
            catch (IOException failure) { throw new IllegalStateException("Cannot encode phase decision", failure); }
        });
    }

    private static Outcome refusal(Connection c, Command command, List<EventEnvelope> history) throws SQLException {
        var item = (WorkItemEvent) history.getLast().payload();
        var seen = command.request().item();
        String id = command.id();
        if (command.expected() >= 0 && history.size() != command.expected() || seen != null && !seen.equals(item))
            return new Outcome(409, "work_item_changed", item);
        if (!command.regenerate() && !Objects.equals(item.preparation(), command.observed().preparation()))
            return new Outcome(503, "artifacts_changed_during_read", item);
        var result = command.result();
        if(result!=null) {
            try(PreparedStatement ps=c.prepareStatement("SELECT state FROM work_phase_attempt WHERE id=? AND work_item_id=?")) {
                ps.setObject(1,result.attemptId());ps.setString(2,id);try(ResultSet rs=ps.executeQuery()) {
                    if(rs.next() && "completed".equals(rs.getString(1)))return new Outcome(200,"result_already_applied",item);
                }
            }
            if(!Objects.equals(result.attemptId(),item.progress().attemptId()))return new Outcome(409,"attempt_changed",item);
            if("completed".equals(item.progress().attemptState()))return new Outcome(200,"result_already_applied",item);
            if(!"active".equals(item.workflowStatus()))return new Outcome(409,"item_not_active",item);
            if(!validExecution(item,result,entryMode(history)))return new Outcome(409,"phase_evidence_mismatch",item);
        } else {
            Outcome refused=command.readmit()?WorkReadmission.readmitRefusal(c,history,item):WorkRestart.recheckRefusal(history,item);
            if(refused!=null)return refused;
        }
        return null;
    }

    private Outcome readmit(Connection c, Step step) throws SQLException, IOException {
        var history = step.history();
        var item = (WorkItemEvent) history.getLast().payload();
        var command = step.command();
        var observed = command.observed();
        var evidence = observed.evidence();
        if (command.regenerate() && item.draft() == null) return new Outcome(409, "regenerate_unavailable", item);
        if (evidence.failure() != null) return new Outcome(503, evidence.failure(), null, item, evidence.retryAt());
        if (!Objects.equals(command.request().lastClose(), WorkTicketClosure.lastClose(c, command.id()))
                || evidence.state() != WorkTicket.State.OPEN || evidence.ticketDigest() == null
                || !item.issue().ref().equals(evidence.issue().ref()))
            return new Outcome(409, "readmission_requires_open_ticket", item);
        var next = command.regenerate() ? WorkDraftLifecycle.regenerated(step.next()) : step.next().readmit();
        if (WorkItemLifecycle.EXTERNAL_CLOSURE.equals(item.reason())) {
            var reopening = new WorkReadmission.Reopening(command.request(), observed, next);
            Outcome refused = WorkReadmission.reopenRefusal(c, history, reopening);
            if (refused != null) return refused;
        }
        if (command.regenerate()) return transitions.enterRegenerated(c, history, next, "regenerate:" + UUID.randomUUID());
        store.appendDecision(c, history, next, "readmit:" + UUID.randomUUID());
        history = store.history(command.id());
        return enter(c, new Step(history, next, command, step.unchanged()), entryMode(history));
    }

    private Outcome applyResult(Connection c, Step step) throws SQLException, IOException {
        var history = step.history();
        var item = (WorkItemEvent) history.getLast().payload();
        var entered = entryMode(history);
        var next = step.next();
        var result = step.command().result();
        String id = step.command().id();
        if(!result.successful() && "verify".equals(item.phase())
            && result.execution()!=null && result.execution().verification()!=null) {
            return notPassed.apply(c,history,new WorkVerifyNotPassed.NotPassed(item,next,result,step.command().observed));
        }
        WorkProgress progress=next.progress().finish(result.wallSeconds(),result.costMillicents(),result.calls());
        if(result.execution()!=null)progress=progress.withExecution(result.execution());
        if(!result.usageKnown())progress=progress.unknownUsage();
        if(result.successful())progress=WorkStepLifecycle.composedStepCompleted(item,progress,entered);
        if (!result.successful() && entered.fixesPullRequest() && "build".equals(item.phase()))
            return failedRepair(c, step, progress);
        next=state(next,result.successful()?"awaiting_input":"failed",result.successful()?"phase_completed":"phase_failed",
                result.successful()?"PHASE_COMPLETED":"PHASE_FAILED",next.gate(),progress);
        next=transitions.decide(c,new Decision(history,next,"phase-result:"+result.attemptId()));
        if(!result.successful())return new Outcome(200,next.reason(),next);
        history=store.history(id);
        WorkItemEvent stepped=WorkStepLifecycle.asks(item,entered)?WorkStepLifecycle.next(next):null;
        if(stepped!=null){store.appendDecision(c,history,stepped,"step-completed:"+result.attemptId());history=store.history(id);next=stepped;
            if(WorkStepLifecycle.NO_CHANGE.equals(stepped.reason()))return new Outcome(200,stepped.reason(),stepped);}
        else next=next.decision(next.policyRevision(),next.authority(),next.policy(),nextPhase(item.phase()),next.workflowStatus(),next.reason(),next.milestone(),next.gate(),next.progress());
        return enter(c, new Step(history, next, step.command(), step.unchanged()), stepped == null ? entered : entryMode(history));
    }

    private Outcome failedRepair(Connection c, Step step, WorkProgress progress) throws SQLException, IOException {
        var history = step.history();
        var next = step.next();
        var failed = state(next, next.workflowStatus(), next.reason(), next.milestone(), next.gate(), progress);
        next = entryMode(history) == WorkItemLifecycle.EntryMode.LAND_FIX
                ? WorkItemLifecycle.landHanded(failed, "land_fix_run_failed")
                : WorkReviewFixFailure.handed(c, WorkReviewFixLifecycle.request(facts(history)), failed);
        store.appendDecision(c, history, next, "phase-result:" + step.command().result().attemptId());
        return new Outcome(200, next.reason(), next);
    }

    private Outcome enter(Connection c, Step step, WorkItemLifecycle.EntryMode mode) throws SQLException, IOException {
        var history = step.history();
        var next = step.next();
        var observed = step.command().observed();
        var id = step.command().id();
        var expected = step.command().expected();
        if(observed.evidence().failure()!=null)next=state(next,"awaiting_input",observed.evidence().failure(),"AUTHORITY_UNAVAILABLE",next.gate(),next.progress().reserve(false));
        else if(observed.artifacts().failure()!=null)next=state(next,"awaiting_input",observed.artifacts().failure(),"ARTIFACTS_REQUIRED",next.gate(),next.progress().reserve(false));
        else {
            next=transitions.enterPrepared(c,history,next,false,clock.now(),mode,observed.artifacts());
            history=store.history(id);
        }
        if (step.command().request().item() != null && !step.command().readmit() && expected > 0) {
            var outcome = publicationRecheck.transition(c, new WorkPublicationRecheck.Transition(history, store, expected),
                    new WorkPublicationRecheck.Evidence(facts(WorkReviewRecheckHistory.handed(history)), observed, next, step.unchanged()));
            if (outcome != null) return outcome;
        }
        next=transitions.decide(c,new Decision(history,next,"transition:"+UUID.randomUUID()));
        // The rule travels only when the artifacts are what stopped the item; an authority
        // outage checked first owns the reason, and naming a plan rule there would mislead.
        String detail=observed.evidence().failure()==null && observed.artifacts().failure()!=null?observed.artifacts().detail():null;
        return new Outcome(200,next.reason(),detail,next);
    }

    /** Outside a land fix a build proves a fresh checkpoint, which no pull request holds yet. */
    private static boolean builtFresh(WorkExecution proof) {
        return proof.pullRequest()==null;
    }
    /** A land fix's build carries the pull request it fixes. */
    private static boolean builtOnFixedPullRequest(WorkExecution proof,WorkExecution previous) {
        return previous!=null && previous.pullRequest()!=null && previous.pullRequest().equals(proof.pullRequest());
    }

    private static boolean validExecution(WorkItemEvent item,PhaseResult result,WorkItemLifecycle.EntryMode mode) {
        WorkExecution proof=result.execution(),previous=item.progress().execution();
        // Older policy-only histories carry no build execution. They cannot authorize a delivery;
        // the capability/effect checks require its evidence independently.
        if(proof==null)return !result.successful() || previous==null || !Set.of("verify","deliver","review").contains(item.phase());
        return switch(item.phase()) {
            case "build" -> proof.build().workItemId().equals(item.workItemId()) && proof.build().generation()==item.generation()
                    && proof.build().buildAttemptId().equals(result.attemptId()) && item.preparation()!=null
                    && proof.build().preparationBinding().equals(item.preparation().binding())
                    && proof.verificationAttempt()==null && proof.reviewId()==null
                    && (mode.fixesPullRequest()?builtOnFixedPullRequest(proof,previous):builtFresh(proof));
            // The M4 result, never a bare attempt id: a success flag without an outcome verified nothing.
            case "verify" -> previous!=null && proof.verification()!=null && proof.verificationAttempt().equals(result.attemptId())
                    && proof.verification().passed()==result.successful() && proof.equals(previous.verified(proof.verification()));
            case "deliver" -> previous!=null && previous.verificationAttempt()!=null && proof.pullRequest()!=null
                    && proof.equals(previous.delivered(proof.pullRequest()));
            case "review" -> previous!=null && previous.pullRequest()!=null && proof.reviewId()!=null
                    && proof.equals(previous.reviewed(proof.reviewId()));
            default -> false;
        };
    }

}
