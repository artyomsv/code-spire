package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.*;
import dev.codespire.contract.review.*;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.pipeline.DomainEventSink;
import io.quarkus.test.junit.*;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

abstract class DeliveredReviewFixture extends WorkPreparedFixture {
    @Inject dev.codespire.encryption.EncryptionService encryption;
    @Inject WorkDelivery delivery;
    @Inject WorkReview observer;
    @Inject WorkRunTransport transport;
    @Inject RunResultSaga saga;
    @Inject FactoryRunProjection runs;
    @Inject ReviewProjection reviews;
    @Inject DomainEventSink domain;
    UUID reviewer;
    String review;
    @BeforeEach void explicitPriorVerificationAndReviewer() {
        // Verify, delivery and review observation are production; only the buses are TEST boundaries.
        QuarkusMock.installMockForType(new WorkPublicationTransport(){@Override public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command){return new RunLaunch.Dispatched();}},WorkPublicationTransport.class);
        reviewer=UUID.fromString(providers.create(new ProviderInput("TEST-reviewer-"+UUID.randomUUID(),"github",forge.baseUrl(),
                "bearer",null,"TEST-reviewer-secret","TEST-reviewer",true,List.of(),"TEST-reviewer",null,"REVIEWER")).id());
        dev.codespire.orchestrator.repository.RepositoryView repositoryRow=repositories.get(repository).orElseThrow();dev.codespire.contract.scm.RepoRef repo=sources.get(source).orElseThrow().repository();
        repositories.update(repository,repositoryRow.revision(),new RepositoryInput("github",forge.baseUrl(),repo.workspace(),repo.slug(),true,reviewer,account));
        forge.stubFor(get(urlPathEqualTo("/repos/"+scope+"/pulls")).willReturn(okJson("[]")));
        forge.stubFor(post(urlPathEqualTo("/repos/"+scope+"/pulls")).willReturn(okJson("{\"number\":901,\"html_url\":\"https://forge.example.test/TEST-pull/901\",\"draft\":false}")));
    }
    String delivered() throws Exception { return delivered("autonomous"); }
    String delivered(String profile) throws Exception {
        String id=admit(profile,55);register(id);dispatcher.drain();RunCommand.ExecuteWorkRun command=heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(),command.work(),"b".repeat(40),List.of("TEST-file"),Map.of("INPUT",7L),9));
        UUID attempt=verifyPassed(id);delivery.advance(attempt);
        saga.on(new RunResult.RunFinished(command.runId(),"refs/heads/"+command.execution().branch(),List.of("TEST-file"),List.of(),Map.of("INPUT",7L),false, List.of()));
        delivery.advance(attempt);assertEquals("review",store.load(id).phase());
        // A profile that reviews in approve opens a review gate first; the operator approves it, so the review is observed.
        WorkGate gate=store.load(id).gate();
        if(gate!=null && "OPEN".equals(gate.state()) && "review".equals(gate.phase()))
            assertEquals(200,transitions.answer(gate.id(),gate.version(),"TEST-review-answer-"+UUID.randomUUID(),true,null,"TEST-review-admin").status());
        assertEquals("active",store.load(id).workflowStatus(),store.load(id).reason());return id;
    }
    void reviewResult(String id,String head,boolean degraded,boolean blocker) {
        List<Finding> findings=blocker?List.of(new Finding("TEST-file",null,Severity.BLOCKER,"TEST unresolved blocker",null)):List.<Finding>of();
        recordReview(id,head,new ReviewResult(findings,"TEST measured review",ModelUsage.of("TEST-review-model",1,1),false,degraded));
    }
    /** A completed, non-degraded review at the delivered head whose one open finding has this severity. */
    void reviewedWith(String id,Severity severity) {
        List<Finding> findings=List.of(new Finding("TEST-file",null,severity,"TEST unresolved "+severity,null));
        recordReview(id,"b".repeat(40),new ReviewResult(findings,"TEST measured review",ModelUsage.of("TEST-review-model",1,1),false,false));
    }
    void recordReview(String id,String head,ReviewResult result) {
        WorkExecution execution=store.load(id).progress().execution();dev.codespire.contract.scm.RepoRef repo=sources.get(source).orElseThrow().repository();
        review=ReviewIds.reviewId(repo,execution.pullRequest().number());
        FactoryRunProjection.RunView run=runs.find(execution.runId()).orElseThrow();
        assertTrue(reviews.claimRepository(review,repository,repo,901));
        reviews.registerHeader(review,repo,901,"TEST proposed work","TEST author","900123",run.branch(),run.baseBranch(),head,
                execution.pullRequest().url(),"github","reviewing",1);
        reviews.setPrState(review,"OPEN");
        reviews.recordOutcome(review,result,ReviewProjection.STAGE_DONE);reviews.recordOpenFindings(review,result,List.of(),List.of());
        reviews.recordPosted(review,head,"TEST-summary", null);
        domain.on(EventEnvelope.domain(review,0,"TEST-review-completed",null,new DomainEvent.ReviewCompleted(head,"TEST-summary")));
    }
    void waiting(String id,String reason) {
        observer.advance(id);assertEquals("review",store.load(id).phase());assertEquals(reason,store.load(id).reason());
        assertNull(store.load(id).progress().execution().reviewId());
        long revision=store.history(id).size();observer.advance(id);assertEquals(revision,store.history(id).size(),"unchanged waiting evidence must not append forever");
    }
    /**
     * Review auto answers a blocking review with one review fix on the same pull request (artyomsv/code-spire#623): the item
     * rewinds to build, and one batch row holds the findings the rule blocks on.
     */
    void fixStarted(String id,int targets) throws Exception {
        observer.advance(id);
        WorkItemEvent item=store.load(id);
        assertEquals("build",item.phase(),item.reason());assertEquals("active",item.workflowStatus(),item.reason());
        assertTrue(store.history(id).stream().anyMatch(event->WorkReviewFixLifecycle.REVIEW_FIX_REQUESTED.equals(((WorkItemEvent)event.payload()).milestone())));
        assertEquals(1,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND state='fixing'",id));
        assertEquals(targets,count("SELECT target_count FROM work_review_fix WHERE work_item_id=?",id));
    }
    void openedAsDraft() { openedAsDraft("open"); }
    void openedAsDraft(String state) {
        forge.stubFor(post(urlPathEqualTo("/repos/"+scope+"/pulls")).willReturn(okJson("{\"number\":901,\"html_url\":\"https://forge.example.test/TEST-pull/901\",\"draft\":true}")));
        forge.stubFor(get(urlPathEqualTo("/repos/"+scope+"/pulls/901")).willReturn(okJson(
                "{\"number\":901,\"html_url\":\"https://forge.example.test/TEST-pull/901\",\"draft\":true,\"node_id\":\"TEST-node-901\",\"state\":\""+state+"\"}")));
    }
    @Override @AfterEach void cleanWork() throws Exception {
        if(review!=null){execute("DELETE FROM review_post_pending WHERE review_id=?",review);execute("DELETE FROM review_event WHERE review_id=?",review);execute("DELETE FROM review_status WHERE review_id=?",review);}
        try{super.cleanWork();}finally{if(reviewer!=null)execute("DELETE FROM scm_provider WHERE id=?",reviewer);}
    }
}
