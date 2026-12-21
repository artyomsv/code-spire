package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.*;
import dev.codespire.contract.review.*;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkLandFixFixture extends WorkLandFixture {
    static final String FIXED="f".repeat(40),PERSON="900123";
    @Inject WorkGateChannels channels;
    @Inject dev.codespire.encryption.EncryptionService encryption;
    final List<RunCommand.PublishWorkRun> publications=new ArrayList<>();
    int reviewEvents=1;

    // The fixture's transport answers Dispatched and keeps nothing; the permit a land fix is given is what these tests read.
    @BeforeEach void capturePublications() {
        QuarkusMock.installMockForType(new WorkPublicationTransport(){
            @Override public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command){publications.add(command);return new RunLaunch.Dispatched();}
        },WorkPublicationTransport.class);
    }

    String itemBranch() {return heldCommands.getFirst().execution().branch();}
    RunCommand.ExecuteWorkRun dispatchedFix() {
        int before=heldCommands.size();dispatcher.drain();
        assertEquals(before+1,heldCommands.size(),"one fix run is dispatched");
        return heldCommands.getLast();
    }
    /** The fix reports its checkpoint and verify passes it. @return the deliver attempt */
    UUID built(String id,RunCommand.ExecuteWorkRun fix,String head) {
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),head,List.of("TEST-file"),Map.of("INPUT",7L),9));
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
    /** The reviewer's result on {@code head}, recorded the way the review pipeline records it. */
    void reviewedAt(String id,String head,boolean blocker) {
        WorkExecution execution=store.load(id).progress().execution();RepoRef repo=sources.get(source).orElseThrow().repository();
        review=ReviewIds.reviewId(repo,execution.pullRequest().number());
        FactoryRunProjection.RunView run=runs.find(execution.runId()).orElseThrow();
        reviews.claimRepository(review,repository,repo,901);
        reviews.registerHeader(review,repo,901,"TEST proposed work","TEST author","900123",run.branch(),run.baseBranch(),head,
                execution.pullRequest().url(),"github","reviewing",1);
        reviews.setPrState(review,"OPEN");
        List<Finding> findings=blocker?List.of(new Finding("TEST-file",null,Severity.BLOCKER,"TEST unresolved blocker",null)):List.of();
        ReviewResult result=new ReviewResult(findings,"TEST measured review",ModelUsage.of("TEST-review-model",1,1),false,false);
        reviews.recordOutcome(review,result,ReviewProjection.STAGE_DONE);reviews.recordOpenFindings(review,result,List.of(),List.of());
        reviews.recordPosted(review,head,"TEST-summary", null);
        domain.on(EventEnvelope.domain(review,reviewEvents++,"TEST-review-completed",null,new DomainEvent.ReviewCompleted(head,"TEST-summary")));
    }
    /** One whole fix of an approved land the sweep just turned into a fix, up to the land gate on {@code head}. */
    RunCommand.PublishWorkRun fixedTo(String id,String head) {
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        RunCommand.PublishWorkRun permit=pushed(id,fix,built(id,fix,head));
        assertEquals("review",store.load(id).phase(),store.load(id).reason());
        reviewedAt(id,head,false);observer.advance(id);
        WorkItemEvent item=store.load(id);
        assertEquals("land",item.phase());assertEquals("waiting_approval",item.workflowStatus(),item.reason());
        assertEquals(head,item.gate().artifact(),"the new land gate is on the fixed head");
        return permit;
    }
    String latestEffect(String id,String column) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(
                "SELECT "+column+" FROM work_land_effect WHERE work_item_id=? ORDER BY created_at DESC LIMIT 1")) {
            ps.setString(1,id);try(ResultSet rs=ps.executeQuery()){assertTrue(rs.next(),"no land effect");return rs.getString(1);}
        }
    }
    void handedAtLand(String id,String reason) {
        WorkItemEvent item=store.load(id);
        assertEquals("land",item.phase());assertEquals("awaiting_input",item.workflowStatus());assertEquals(reason,item.reason());
    }
    /** Retry land as the operator, on the pull request head the test's GitHub reports. */
    WorkItemTransitions.Outcome retryLand(String id) {
        return control.retryLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-land-admin","TEST-retry land"));
    }
    void fixAttempts(int attempts) {
        landSettings.save(repository,new LandSettings.Input(0,"merge","comment",attempts),"TEST-land-admin");
    }
    long pullRequestsOpened() {return forge.countRequestsMatching(postRequestedFor(urlPathEqualTo("/repos/"+scope+"/pulls")).build()).getCount();}
    IntegrationEvent.RepositoryActivity onGitHub(String id,String kind,String sender,String mergedBy) {
        WorkItemEvent item=store.load(id);
        return new IntegrationEvent.RepositoryActivity(sources.get(source).orElseThrow().repository(),kind,sender,"refs/heads/"+item.control().branch(),
                HEAD,item.progress().execution().pullRequest().number(),null,null,false).withMergedBy(mergedBy);
    }

    /** No build or review attempt of this item is left started, so the next one in this generation can start. */
    void noAttemptLeftStarted(String id) throws SQLException {
        assertEquals(0,count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND state='started'",id));
    }
}
