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

@QuarkusTest
@TestSecurity(user="TEST-review-admin",roles="spire-admin")
class WorkReviewIT extends WorkPreparedFixture {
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
        var repositoryRow=repositories.get(repository).orElseThrow();var repo=sources.get(source).orElseThrow().repository();
        repositories.update(repository,repositoryRow.revision(),new RepositoryInput("github",forge.baseUrl(),repo.workspace(),repo.slug(),true,reviewer,account));
        forge.stubFor(get(urlPathEqualTo("/repos/"+scope+"/pulls")).willReturn(okJson("[]")));
        forge.stubFor(post(urlPathEqualTo("/repos/"+scope+"/pulls")).willReturn(okJson("{\"number\":901,\"html_url\":\"https://forge.example.test/TEST-pull/901\",\"draft\":false}")));
    }
    String delivered() throws Exception { return delivered("autonomous"); }
    String delivered(String profile) throws Exception {
        String id=admit(profile,55);register(id);dispatcher.drain();var command=heldCommands.getLast();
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
        var findings=blocker?List.of(new Finding("TEST-file",null,Severity.BLOCKER,"TEST unresolved blocker",null)):List.<Finding>of();
        recordReview(id,head,new ReviewResult(findings,"TEST measured review",ModelUsage.of("TEST-review-model",1,1),false,degraded));
    }
    /** A completed, non-degraded review at the delivered head whose one open finding has this severity. */
    void reviewedWith(String id,Severity severity) {
        var findings=List.of(new Finding("TEST-file",null,severity,"TEST unresolved "+severity,null));
        recordReview(id,"b".repeat(40),new ReviewResult(findings,"TEST measured review",ModelUsage.of("TEST-review-model",1,1),false,false));
    }
    void recordReview(String id,String head,ReviewResult result) {
        var execution=store.load(id).progress().execution();var repo=sources.get(source).orElseThrow().repository();
        review=ReviewIds.reviewId(repo,execution.pullRequest().number());
        var run=runs.find(execution.runId()).orElseThrow();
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
        var item=store.load(id);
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
    /** The reviewer skips drafts, so a draft delivery is marked ready once, and then reviewed (item #41, 2026-10-08). */
    @Test void aDraftDeliveryIsMarkedReadyOnceAndThenReviewed() throws Exception {
        openedAsDraft();
        forge.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson("{\"data\":{\"markPullRequestReadyForReview\":{\"pullRequest\":{\"isDraft\":false}}}}")));
        String id=delivered("autonomous-draft");assertEquals(Boolean.TRUE,store.load(id).progress().execution().pullRequest().draft());

        waiting(id,"review_result_pending");
        forge.verify(1,postRequestedFor(urlEqualTo("/graphql")).withRequestBody(matchingJsonPath("$.variables.id",equalTo("TEST-node-901"))));
        reviewResult(id,"b".repeat(40),false,false);observer.advance(id);
        assertEquals("land",store.load(id).phase());
        forge.verify(1,postRequestedFor(urlEqualTo("/graphql")));
    }
    /** A forge that cannot be asked now leaves the item waiting with a reason, and is asked again. */
    @Test void aDraftThatCannotBeMarkedReadyWaitsAndIsTriedAgain() throws Exception {
        openedAsDraft();
        forge.stubFor(post(urlEqualTo("/graphql")).willReturn(aResponse().withStatus(502)));
        String id=delivered("autonomous-draft");

        waiting(id,"ready_for_review_pending");
        forge.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson("{\"data\":{\"markPullRequestReadyForReview\":{\"pullRequest\":{\"isDraft\":false}}}}")));
        observer.advance(id);assertEquals("review_result_pending",store.load(id).reason());
    }
    @Test void anObservedCleanReviewReachesLandWithoutInventingMergeCapability() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);observer.advance(id);
        var item=store.load(id);assertEquals("land",item.phase());assertEquals("capability_unavailable",item.workflowStatus());assertEquals("land_capability_unavailable",item.reason());
        assertEquals(review,item.progress().execution().reviewId());assertEquals(1,item.progress().calls());assertFalse(item.progress().reserved());
    }
    @Test void aMissingReviewDoesNotBecomeAPassingPhase() throws Exception {String id=delivered();waiting(id,"review_result_pending");}
    @Test void aReviewOfAnotherHeadCannotAuthorizeLand() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        // Only the reviewed head is wrong; a second wrong posted head would hide a deleted guard.
        execute("UPDATE review_status SET commit_sha=repeat('c',40) WHERE review_id=?",review);
        assertEquals(1,count("SELECT count(*) FROM review_status WHERE review_id=? AND commit_sha=repeat('c',40) AND last_posted_commit=repeat('b',40)",review));
        waiting(id,"review_head_not_observed");
    }
    @Test void anUnpostedHeadCannotAuthorizeLand() throws Exception {String id=delivered();reviewResult(id,"b".repeat(40),false,false);execute("UPDATE review_status SET last_posted_commit=NULL WHERE review_id=?",review);waiting(id,"review_head_not_observed");}
    /** A running or failed review of this head says what it is doing, rather than that its result is missing (item #41). */
    @Test void aPartWithAStandingVerdictCannotAdvanceWorkUntilTheLastPart() throws Exception {
        String id=delivered();
        String head="b".repeat(40);
        reviewResult(id,head,false,false);
        execute("UPDATE review_status SET status='reviewing',post_state='pending' WHERE review_id=?",review);
        var due=java.time.Instant.parse("2099-12-24T12:01:00Z");
        reviews.pace(new IntegrationEvent.PostProgress(review,head,reviews.runTokenOf(review).orElseThrow(),1,0,due));
        assertEquals(1,count("SELECT count(*) FROM review_status WHERE review_id=? AND post_wait_reason='pacing'",review));
        waiting(id,"review_post_pacing");
        assertEquals(due,resource.get(id).postNextAttemptAt());
        var params = new WorkItemListParams();
        params.repo = repository.toString();
        var listed = resource.list(params).items().stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        assertEquals("review_post_pacing", listed.reason());
        assertNull(listed.postNextAttemptAt(), "the list uses the newest event without reading the live deadline");
        execute("UPDATE review_status SET status='completed',post_state='posted',retry_at=NULL,post_resume_at=NULL,post_wait_reason=NULL WHERE review_id=?",review);
        assertNull(resource.get(id).postNextAttemptAt());
        observer.advance(id);
        assertEquals("land",store.load(id).phase());
    }

    @Test void postingDeadlineChangesWithoutAnItemEventAndFailureKeepsOnlyTheInternalMinimum() throws Exception {
        String id=delivered();
        reviewResult(id,"b".repeat(40),false,false);
        execute("""
                UPDATE review_status SET status='reviewing',post_state='pending',post_wait_reason='content_creation',
                    retry_at='2099-12-24 12:01:00Z',post_resume_at='2099-12-24 12:01:00Z' WHERE review_id=?
                """,review);
        waiting(id,"review_post_content_creation");
        io.restassured.RestAssured.given().get("/api/work-items/"+id).then().statusCode(200)
                .body("reason",org.hamcrest.Matchers.is("review_post_content_creation"),
                        "postNextAttemptAt",org.hamcrest.Matchers.is("2099-12-24T12:01:00Z"));
        long revision=resource.get(id).revision();
        try(var tap=NoticeTap.listen()) {
            var quiet=java.time.Duration.ofMillis(300);
            tap.drain(quiet);
            execute("UPDATE review_status SET post_resume_at=post_resume_at+interval '1 minute' WHERE review_id=?",review);
            assertTrue(tap.drain(quiet).contains(id));
        }
        var changed=resource.get(id);
        assertEquals(revision,changed.revision());
        assertEquals(java.time.Instant.parse("2099-12-24T12:02:00Z"),changed.postNextAttemptAt());
        execute("UPDATE review_status SET post_wait_reason='backoff' WHERE review_id=?",review);
        assertEquals("review_post_backoff",resource.get(id).reason());
        execute("UPDATE review_status SET post_wait_reason=NULL,retry_at=NULL WHERE review_id=?",review);
        assertEquals("review_in_progress",resource.get(id).reason());
        assertNull(resource.get(id).postNextAttemptAt());
        execute("UPDATE review_status SET status='failed',post_state='failed',post_wait_reason='content_creation' WHERE review_id=?",review);
        waiting(id,"review_post_unavailable");
        assertNull(resource.get(id).postNextAttemptAt());
        assertEquals(1,count("SELECT count(*) FROM review_status WHERE review_id=? AND post_resume_at IS NOT NULL",review));
    }

    @Test void failedPostingExposesOnlyWhetherItsOwnHoldIsReadable() throws Exception {
        String id=delivered();
        String head="b".repeat(40);
        reviewResult(id,head,false,false);
        String token=reviews.runTokenOf(review).orElseThrow();
        var post=new dev.codespire.contract.command.ActionCommand.PostComments(review,ReviewIds.parse(review).repo(),901,head,
                new ReviewResult(List.of(),"TEST-private-summary",ModelUsage.of("TEST-model",1,1)),null).withRunToken(token);
        String json=mapper.writerFor(dev.codespire.contract.command.ActionCommand.class).writeValueAsString(post);
        execute("UPDATE review_status SET status='failed',post_state='failed' WHERE review_id=?",review);
        try(var c=dataSource.getConnection();var ps=c.prepareStatement(
                "INSERT INTO review_post_pending(review_id,commit_sha,run_token,post) VALUES (?,?,?,?)")) {
            ps.setString(1,review);
            ps.setString(2,head);
            ps.setString(3,token);
            ps.setString(4,encryption.encryptString(json,review));
            ps.executeUpdate();
        }
        execute("UPDATE review_status SET run_round=NULL WHERE review_id=?",review);
        assertEquals("review_post_unavailable",resource.get(id).reason());
        execute("UPDATE review_status SET run_round=1 WHERE review_id=?",review);
        waiting(id,"review_post_failed");
        var view=resource.get(id);
        assertEquals("review_post_failed",view.reason());
        assertNull(view.postNextAttemptAt());
        assertFalse(mapper.writeValueAsString(view).contains("TEST-private-summary"));
        execute("UPDATE review_post_pending SET run_token='TEST-older' WHERE review_id=?",review);
        assertEquals("review_post_unavailable",resource.get(id).reason());
        execute("UPDATE review_post_pending p SET post='TEST-invalid',run_token=s.run_token FROM review_status s "
                +"WHERE s.review_id=p.review_id AND p.review_id=?",review);
        assertEquals("review_post_unavailable",resource.get(id).reason());
    }

    @Test void aPostingWaitBelongsOnlyToItsHeadAndRun() throws Exception {
        String id=delivered();
        reviewResult(id,"b".repeat(40),false,false);
        String pause="UPDATE review_status SET status='reviewing',post_state='pending',post_wait_reason='pacing',"
                +"retry_at=now()+interval '1 hour',post_resume_at=now()+interval '1 hour' WHERE review_id=?";
        execute(pause,review);
        waiting(id,"review_post_pacing");
        execute("UPDATE review_status SET run_token='TEST-new-run' WHERE review_id=?",review);
        assertEquals("review_in_progress",resource.get(id).reason());
        assertNull(resource.get(id).postNextAttemptAt());
        execute("UPDATE review_status SET commit_sha=repeat('c',40) WHERE review_id=?",review);
        execute(pause,review);
        assertEquals("review_head_not_observed",resource.get(id).reason());
        assertNull(resource.get(id).postNextAttemptAt());
        waiting(id,"review_head_not_observed");
    }

    @Test void aRunningReviewOfThisHeadSaysItIsInProgress() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET status='reviewing',last_posted_commit=NULL WHERE review_id=?",review);
        waiting(id,"review_in_progress");
    }
    @Test void aFailedReviewOfThisHeadSaysItFailed() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET status='failed',last_posted_commit=NULL WHERE review_id=?",review);
        waiting(id,"review_failed");
    }
    /** V121: a review waiting for its head's checks is on its way, not over. */
    @Test void aReviewWaitingForChecksSaysItIsInProgress() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET status='waiting_for_checks',last_posted_commit=NULL WHERE review_id=?",review);
        waiting(id,"review_in_progress");
    }
    /** V121: a review skipped because its checks failed is over, and says so. */
    @Test void aSkippedReviewSaysItWasSkipped() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET status='skipped',last_posted_commit=NULL WHERE review_id=?",review);
        waiting(id,"review_skipped");
    }
    /** Review of PR #184 (I2): a review that is over but not completed names what happened, not "in progress". */
    @Test void aRefusedReviewOfThisHeadSaysItWasRefused() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET status='refused',last_posted_commit=NULL WHERE review_id=?",review);
        waiting(id,"review_refused");
    }
    /** Review of PR #184 (I3): a closed draft is refused once, and not asked about again on every pass. */
    @Test void aClosedDraftIsNotAskedAboutOnEveryPass() throws Exception {
        openedAsDraft("closed");
        String id=delivered("autonomous-draft");
        waiting(id,"review_pr_not_open");
        observer.advance(id);
        forge.verify(1,getRequestedFor(urlPathEqualTo("/repos/"+scope+"/pulls/901")));
        forge.verify(0,postRequestedFor(urlEqualTo("/graphql")));
    }
    @Test void aDegradedReviewDoesNotBecomeAPassingPhase() throws Exception {String id=delivered();reviewResult(id,"b".repeat(40),true,false);waiting(id,"review_result_pending");}
    @Test void openBlockersStartAReviewFix() throws Exception {String id=delivered();reviewResult(id,"b".repeat(40),false,true);fixStarted(id,1);}
    /** Every Review mode but auto keeps today's wait for a person (artyomsv/code-spire#623). */
    @Test void openBlockersKeepLandWaitingUnderReviewApprove() throws Exception {
        String id=delivered("autonomous-review-approve");reviewResult(id,"b".repeat(40),false,true);waiting(id,"review_blockers_open");
        assertEquals(0,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?",id));
    }
    // --- "Block approval at" (V115): the land gate counts at the repository's level ---
    void blockApprovalAt(String level) {
        var row=repositories.get(repository).orElseThrow();var repo=sources.get(source).orElseThrow().repository();
        repositories.update(repository,row.revision(),new RepositoryInput("github",forge.baseUrl(),repo.workspace(),repo.slug(),true,reviewer,account,null,null,null,level));
    }
    void reachesLand(String id) {
        observer.advance(id);assertEquals("land",store.load(id).phase());assertEquals(review,store.load(id).progress().execution().reviewId());
    }
    @Test void aMajorOnlyReviewHoldsLandAtMajor() throws Exception {blockApprovalAt("MAJOR");String id=delivered();reviewedWith(id,Severity.MAJOR);fixStarted(id,1);}
    @Test void aMajorOnlyReviewReachesLandAtBlocker() throws Exception {String id=delivered();reviewedWith(id,Severity.MAJOR);reachesLand(id);}
    @Test void aMinorOnlyReviewHoldsLandAtMinor() throws Exception {blockApprovalAt("MINOR");String id=delivered();reviewedWith(id,Severity.MINOR);fixStarted(id,1);}
    /**
     * The reported case (2026-12-20): at Major, one Major and five Minor findings. The Major starts the batch, and the batch
     * fixes all six: the loop saves people work, it does not leave the Minor findings for one.
     */
    @Test void whatBlocksStartsTheBatchAndEveryOpenFindingIsFixed() throws Exception {
        blockApprovalAt("MAJOR");String id=delivered();
        List<Finding> findings=new ArrayList<>(List.of(new Finding("src/TEST-major.java",new LineRange(3,3),Severity.MAJOR,"TEST the major one",null)));
        for(int line=1;line<=5;line++)findings.add(new Finding("src/TEST-minor-"+line+".java",new LineRange(line,line),Severity.MINOR,"TEST minor "+line,null));
        recordReview(id,"b".repeat(40),new ReviewResult(findings,"TEST measured review",ModelUsage.of("TEST-review-model",1,1),false,false));
        fixStarted(id,6);
    }
    @Test void aMinorOnlyReviewReachesLandAtMajor() throws Exception {blockApprovalAt("MAJOR");String id=delivered();reviewedWith(id,Severity.MINOR);reachesLand(id);}
    @Test void aNitNeverHoldsLandAtMinor() throws Exception {blockApprovalAt("MINOR");String id=delivered();reviewedWith(id,Severity.NIT);reachesLand(id);}
    /** Severity ladder: a finding in a document does not hold land, at any level; the same one in code does (above). */
    @Test void aDocumentMajorReachesLandAtMajor() throws Exception {
        blockApprovalAt("MAJOR");String id=delivered();
        var findings=List.of(new Finding("docs/TEST-runbook.md",null,Severity.MAJOR,"TEST unresolved document",null));
        recordReview(id,"b".repeat(40),new ReviewResult(findings,"TEST measured review",ModelUsage.of("TEST-review-model",1,1),false,false));
        reachesLand(id);
    }
    /** Round-aware re-review (V134): from the Major threshold a repository at Minor holds land only at Major, as the verdict did. */
    @Test void aMinorOnlyReviewReachesLandFromTheRoundThreshold() throws Exception {
        blockApprovalAt("MINOR");String id=delivered();reviewedWith(id,Severity.MINOR);
        for(long sequence=9001;sequence<=9003;sequence++)executeWith("INSERT INTO event_log (event_id,stream_id,sequence,event_type,payload,occurred_at) VALUES (?,?,?,'ReviewCompleted',?,now())",java.util.UUID.randomUUID(),review,sequence,"{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        // The review id is the same for every test of this class: the posted reviews must not outlive this one.
        try{reachesLand(id);}finally{executeWith("DELETE FROM event_log WHERE stream_id=? AND sequence BETWEEN 9001 AND 9003",review);}
    }
    @Test void aClosedPullRequestCannotAuthorizeLand() throws Exception {String id=delivered();reviewResult(id,"b".repeat(40),false,false);reviews.setPrState(review,"DECLINED");waiting(id,"review_pr_not_open");}
    @Test void unreadableEvidenceCannotMasqueradeAsZeroFindings() throws Exception {String id=delivered();reviewResult(id,"b".repeat(40),false,false);execute("UPDATE review_status SET findings_json='TEST-unreadable-ciphertext' WHERE review_id=?",review);waiting(id,"review_evidence_unreadable");}
    @Test void anArchivedPullRequestCannotAuthorizeLand() throws Exception {String id=delivered();reviewResult(id,"b".repeat(40),false,false);execute("UPDATE review_status SET archived_at=now() WHERE review_id=?",review);waiting(id,"review_pr_not_open");}
    @Test void missingFindingEvidenceCannotAuthorizeLand() throws Exception {String id=delivered();reviewResult(id,"b".repeat(40),false,false);execute("UPDATE review_status SET open_findings_json=NULL WHERE review_id=?",review);waiting(id,"review_evidence_unreadable");}
    @Test void anObjectCannotMasqueradeAsAnEmptyFindingArray() throws Exception {String id=delivered();reviewResult(id,"b".repeat(40),false,false);execute("UPDATE review_status SET findings_json='{}' WHERE review_id=?",review);waiting(id,"review_evidence_unreadable");}
    @Test void malformedFindingEntriesCannotAuthorizeLand() throws Exception {String id=delivered();reviewResult(id,"b".repeat(40),false,false);execute("UPDATE review_status SET findings_json='[{}]' WHERE review_id=?",review);waiting(id,"review_evidence_unreadable");}
    @Test void unknownReconciliationVerdictsCannotAuthorizeLand() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET reconciliation_json='[{\"loc\":\"TEST-file\",\"msg\":\"TEST-finding\",\"sev\":\"nit\",\"status\":\"TEST-UNKNOWN\"}]' WHERE review_id=?",review);
        waiting(id,"review_evidence_unreadable");
    }
    /** The count drops the whole list for one field of a wrong type, so this open blocker would count as none. */
    @Test void aCarriedBlockerThatCannotBeDecodedCannotAuthorizeLand() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET reconciliation_json='[{\"loc\":\"TEST-file\",\"msg\":\"TEST-finding\",\"sev\":\"critical\",\"status\":\"STILL_OPEN\",\"threadRef\":{}}]' WHERE review_id=?",review);
        waiting(id,"review_evidence_unreadable");
    }
    @Test void resolvedReconciliationEvidenceCanReachLand() throws Exception {
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET reconciliation_json='[{\"loc\":\"TEST-file\",\"msg\":\"TEST-finding\",\"sev\":\"nit\",\"status\":\"RESOLVED\"}]' WHERE review_id=?",review);
        observer.advance(id);assertEquals("land",store.load(id).phase());assertEquals(review,store.load(id).progress().execution().reviewId());
    }
    // --- the factory asks for the reviewer (ADR-047 D9) ---
    String requested() { return "/repos/"+scope+"/pulls/901/requested_reviewers"; }
    void reviewerRequestAccepted() { forge.stubFor(post(urlEqualTo(requested())).willReturn(aResponse().withStatus(201).withBody("{\"requested_reviewers\":[{\"login\":\"TEST-reviewer\"}]}"))); }

    /** Once per attempt and pull request, with a durable receipt, so a restart does not ask twice. */
    @Test void aReadyPullRequestRequestsTheReviewerOnce() throws Exception {
        reviewerRequestAccepted();
        String id=delivered();observer.advance(id);observer.advance(id);
        forge.verify(1,postRequestedFor(urlEqualTo(requested())).withRequestBody(equalToJson("{\"reviewers\":[\"TEST-reviewer\"]}")));
        assertEquals(1,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND channel='factory' AND outcome='reviewer_requested'",id));
    }
    @Test void aRefusedRequestIsAReceiptAndTheReasonOfTheWait() throws Exception {
        forge.stubFor(post(urlEqualTo(requested())).willReturn(aResponse().withStatus(422).withBody("{\"message\":\"Reviews may only be requested from collaborators.\"}")));
        String id=delivered();waiting(id,"reviewer_not_collaborator");
        assertEquals(1,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND outcome='reviewer_request_refused:reviewer_not_collaborator'",id));
        forge.verify(1,postRequestedFor(urlEqualTo(requested())));
    }
    /** Review of PR #196 (M-5): a fault is not an answer. No receipt is written, so the next pass asks again. */
    @Test void aFaultedRequestIsTriedAgainOnTheNextPass() throws Exception {
        forge.stubFor(post(urlEqualTo(requested())).willReturn(aResponse().withStatus(503)));
        String id=delivered();waiting(id,"review_result_pending");
        assertEquals(0,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'reviewer-request:%'",id));
        // Every faulted pass asked again (delivered() and waiting() may each have run one); the accepted pass asks once more and stops.
        int faulted=forge.countRequestsMatching(postRequestedFor(urlEqualTo(requested())).build()).getCount();
        assertTrue(faulted>=1,"the faulted pass asked");
        reviewerRequestAccepted();observer.advance(id);
        assertEquals(1,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND outcome='reviewer_requested'",id));
        forge.verify(faulted+1,postRequestedFor(urlEqualTo(requested())));
    }
    @Test void noRequestOnceTheBotPostedForThisHead() throws Exception {
        reviewerRequestAccepted();
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);observer.advance(id);
        forge.verify(0,postRequestedFor(urlEqualTo(requested())));
    }
    @Test void aRowAtAnotherHeadDoesNotSuppressTheRequest() throws Exception {
        reviewerRequestAccepted();
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET commit_sha=repeat('c',40) WHERE review_id=?",review);
        observer.advance(id);forge.verify(1,postRequestedFor(urlEqualTo(requested())));
    }
    @Test void aRunningReviewOfThisHeadStillGetsTheRequest() throws Exception {
        reviewerRequestAccepted();
        String id=delivered();reviewResult(id,"b".repeat(40),false,false);
        execute("UPDATE review_status SET status='reviewing',last_posted_commit=NULL WHERE review_id=?",review);
        observer.advance(id);forge.verify(1,postRequestedFor(urlEqualTo(requested())));
    }
    @Override @AfterEach void cleanWork() throws Exception {
        if(review!=null){execute("DELETE FROM review_post_pending WHERE review_id=?",review);execute("DELETE FROM review_event WHERE review_id=?",review);execute("DELETE FROM review_status WHERE review_id=?",review);}
        try{super.cleanWork();}finally{if(reviewer!=null)execute("DELETE FROM scm_provider WHERE id=?",reviewer);}
    }
}
