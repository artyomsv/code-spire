package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.*;
import dev.codespire.contract.review.*;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusMock;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** What the review fix loop's tests share (artyomsv/code-spire#623): a posted review, a batch's run, its push, its hand-off. */
abstract class WorkReviewFixFixture extends WorkContinuedLandFixture {
    static final String FIXED="f".repeat(40),SECOND="9".repeat(40);
    @Inject WorkReviewFixRows reviewFixes;
    @Inject WorkReviewFixResource fixResource;
    @Inject FixDispatch fixDispatch;
    @Inject WorkReviewFixes fixes;
    final List<RunCommand.PublishWorkRun> publications=new ArrayList<>();
    /** The /fix runs whose cancel the broker took. */
    final List<String> withdrawn=new ArrayList<>();
    /** Whether the broker takes a cancel. Each try is in {@link #cancels}. */
    boolean controlFails;
    final List<String> cancels=new ArrayList<>();
    /** While it is busy, no cancel goes out, whoever asks for one. */
    boolean isSenderBusy;
    int wakes;
    int reviewEvents=1;

    @BeforeEach void capturePublications() {
        QuarkusMock.installMockForType(new WorkPublicationTransport(){
            @Override public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command){publications.add(command);return new RunLaunch.Dispatched();}
        },WorkPublicationTransport.class);
    }
    /** The sender of the cancels works in this thread, and finds no cancel of another test. */
    @BeforeEach void sendCancelsHere() throws Exception {
        executeWith("DELETE FROM run_cancel");
        QuarkusMock.installMockForType(new RunCancelWaker(){
            @Override public void soon(Runnable sweep){wakes++;if(!isSenderBusy)sweep.run();}
        },RunCancelWaker.class);
    }
    @Override void onControl(RunCommand command) {
        if(!(command instanceof RunCommand.CancelRun cancel)){super.onControl(command);return;}
        cancels.add(cancel.runId());
        if(controlFails)throw new IllegalStateException("TEST broker away");
        withdrawn.add(cancel.runId());
    }

    static Finding blocker(String message) {return new Finding("TEST-file",null,Severity.BLOCKER,message,null);}
    static Finding minor(String message) {return new Finding("TEST-other-file",null,Severity.MINOR,message,null);}

    /** The reviewer's posted result on {@code head}, recorded the way the review pipeline records it. */
    void reviewedAt(String id,String head,Finding... findings) {
        WorkExecution execution=store.load(id).progress().execution();RepoRef repo=sources.get(source).orElseThrow().repository();
        review=ReviewIds.reviewId(repo,execution.pullRequest().number());
        FactoryRunProjection.RunView run=runs.find(execution.runId()).orElseThrow();
        reviews.claimRepository(review,repository,repo,901);
        reviews.registerHeader(review,repo,901,"TEST proposed work","TEST author","900123",run.branch(),run.baseBranch(),head,
                execution.pullRequest().url(),"github","reviewing",1);
        reviews.setPrState(review,"OPEN");
        projectPosted(head, EventEnvelope.domain(review,reviewEvents++,"TEST-review-completed",null,new DomainEvent.ReviewCompleted(head,"TEST-summary")), findings);
    }
    void projectPosted(String head, EventEnvelope completed, Finding... findings) {
        ReviewResult result=new ReviewResult(List.of(findings),"TEST measured review",ModelUsage.of("TEST-review-model",1,1),false,false);
        reviews.recordOutcome(review,result,ReviewProjection.STAGE_DONE);reviews.recordOpenFindings(review,result,List.of(),List.of());
        DomainEvent.ReviewCompleted outcome = (DomainEvent.ReviewCompleted) completed.payload();
        reviews.recordPosted(review, head, outcome.summaryCommentId(), null);
        domain.on(completed);
    }
    @Override
    RunCommand.ExecuteWorkRun dispatchedFix() {
        int before=heldCommands.size();drainFix();
        if(heldCommands.size()==before)drainFix(); // The first pass may only have asked for the cancel of a stale /fix.
        assertEquals(before+1,heldCommands.size(),"one fix run is dispatched");
        return heldCommands.getLast();
    }
    /** The batch has its place in the queue, and its run is not sent. */
    void fixIsHeldBack() {
        int before=heldCommands.size();drainFix();
        assertEquals(before,heldCommands.size(),"it would run beside a /fix that a worker may still start");
    }
    /** The fix reports its checkpoint and verify passes it. @return the deliver attempt */
    UUID built(String id,RunCommand.ExecuteWorkRun fix,String head) {
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),head,List.of("TEST-file"),Map.of("INPUT",7L),9)
                .withStepSummary(new StepSummary(List.of(),List.of(),List.of())));
        return verifyPassed(id);
    }
    /** Deliver issues the permit, and the held publisher pushes the fix to the item branch. @return the permit */
    RunCommand.PublishWorkRun pushed(String id,RunCommand.ExecuteWorkRun fix,UUID attempt) {
        delivery.advance(attempt);
        RunCommand.PublishWorkRun permit=publications.getLast();
        saga.on(new RunResult.RunFinished(fix.runId(),"refs/heads/"+fix.execution().branch(),List.of("TEST-file"),List.of(),Map.of("INPUT",7L),false, List.of()));
        delivery.advance(attempt);
        return permit;
    }
    /** A blocked review of the delivered head, observed: the first batch is requested and its run dispatched. */
    RunCommand.ExecuteWorkRun firstBatch(String id) {
        reviewedAt(id,HEAD,blocker("TEST unresolved blocker"),minor("TEST lesser finding"));observer.advance(id);
        assertEquals("build",store.load(id).phase(),store.load(id).reason());
        return dispatchedFix();
    }
    /** The first batch's run fails, which hands the item over at review on the head the review held. */
    String handedAfterAFailedRun() throws Exception {
        String id=delivered(61);RunCommand.ExecuteWorkRun fix=firstBatch(id);
        saga.on(new RunResult.RunFailed(fix.runId(),"AGENT_FAILED","TEST-agent failure",false,Map.of("INPUT",1L),List.of()));
        handedAtReview(id,"review_fix_run_failed",HEAD);
        return id;
    }
    /** Continued at review on the person's commit. Its review was asked for and has not come. */
    String personsCommitAtReview() throws Exception {
        String id = delivered(61);
        takenOverAndContinued(id, MOVED);
        observer.advance(id);
        return id;
    }

    /** Reviewed clean there, and waiting at the ordinary land gate. */
    String personsCommitAtLandGate() throws Exception {
        String id = personsCommitAtReview();
        reviewedAt(id, MOVED);
        observer.advance(id);
        WorkItemEvent item = store.load(id);
        assertEquals("land", item.phase(), item.reason());
        assertEquals("waiting_approval", item.workflowStatus(), item.reason());
        assertEquals(MOVED, item.gate().artifact());
        assertFalse(item.progress().execution().deliverable());
        assertFalse(WorkContinuedLand.continued(store.history(id)), "the ordinary land gate");
        return id;
    }

    void handedAtReview(String id,String reason,String head) {
        WorkItemEvent item=store.load(id);
        assertEquals("review",item.phase());assertEquals("awaiting_input",item.workflowStatus());assertEquals(reason,item.reason());
        assertEquals(WorkReviewFixLifecycle.REVIEW_FIX_HANDED,item.milestone());assertNull(item.gate());
        assertEquals(head,item.progress().execution().head(),"the reviewed head, never one the batch built and nobody reviewed");
        assertTrue(WorkReviewFixLifecycle.handedOver(item));
    }
    String batchColumn(String id,int round,String column) throws Exception {
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("SELECT "+column+" FROM work_review_fix WHERE work_item_id=? ORDER BY created_at, fix_id OFFSET ? LIMIT 1")) {
            ps.setString(1,id);ps.setInt(2,round-1);
            try(var rs=ps.executeQuery()){assertTrue(rs.next(),"no batch "+round);return rs.getString(1);}
        }
    }
    void runEnded(String runId,String status) throws Exception {
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("UPDATE factory_run SET status=?,ended_at=now() WHERE run_id=?")) {
            ps.setString(1,status);ps.setString(2,runId);assertEquals(1,ps.executeUpdate());
        }
    }
    WorkItemTransitions.Outcome stop(String id) {
        return control.stopLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-review-fix-admin","TEST-stop"));
    }
    void stoppedByTheOperator(String id) {
        WorkItemEvent item=store.load(id);
        assertEquals("stopped",item.workflowStatus());assertEquals("review_fix_stopped_by_operator",item.reason());
        assertEquals(WorkReviewFixLifecycle.REVIEW_FIX_STOPPED,item.milestone());
    }
    /** A person's /fix of the review, recorded queued as FixRunDispatcher records it. @return its run id */
    String queueManualFix() {
        // Its own run and comment in every test: the database outlives a test, and a run id or comment used twice is refused.
        String unique=UUID.randomUUID().toString();String fixRun="run::github:TEST-WS/TEST-REPO:TEST-fix-"+unique+":1";
        assertTrue(runs.queued(new FactoryRunProjection.QueuedRun(fixRun,"codex","TEST-MODEL","main",HEAD,"TEST-branch","TEST-bot",null)
                .asFixFor(review,"TEST-thread","TEST-comment-"+unique),null,null));
        return fixRun;
    }
    /** A person's /fix that no worker started for 31 minutes, so a batch may take its place. */
    String staleManualFix() throws Exception {
        String fixRun=queueManualFix();queuedSince(fixRun,31);
        return fixRun;
    }
    /** No batch took its place, so it is the only fix there is: its command must still run. */
    void stillWaits(String fixRun) throws Exception {
        assertEquals(List.of(),cancels,"a worker would refuse it");
        assertEquals(0,count("SELECT count(*) FROM run_cancel WHERE run_id=?",fixRun),"it would be sent later");
        assertEquals("queued",runs.find(fixRun).orElseThrow().status());
    }
    /** The start of a run waits for its row, or something waits for a start that is not committed. */
    void untilSomebodyWaitsForTheRow() throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
        while(count("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock' AND query LIKE '%factory_run%'")==0) {
            assertTrue(System.nanoTime()<deadline,"nobody waited for the row in 30 s");
            Thread.sleep(20);
        }
    }
    String runToken() throws Exception {
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("SELECT run_token FROM review_status WHERE review_id=?")) {
            ps.setString(1,review);
            try(var rs=ps.executeQuery()){assertTrue(rs.next());return rs.getString(1);}
        }
    }
    void queuedSince(String runId,int minutes) throws Exception {
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("UPDATE factory_run SET started_at=now()-make_interval(mins=>?) WHERE run_id=?")) {
            ps.setInt(1,minutes);ps.setString(2,runId);assertEquals(1,ps.executeUpdate());
        }
    }
}
