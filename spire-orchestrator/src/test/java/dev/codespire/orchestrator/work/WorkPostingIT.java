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
class WorkPostingIT extends DeliveredReviewFixture {
    @Test void aPartWithAStandingVerdictCannotAdvanceWorkUntilTheLastPart() throws Exception {
        String id=delivered();
        String head="b".repeat(40);
        reviewResult(id,head,false,false);
        execute("UPDATE review_status SET status='reviewing',post_state='pending' WHERE review_id=?",review);
        java.time.Instant due=java.time.Instant.parse("2099-12-24T12:01:00Z");
        reviews.pace(new IntegrationEvent.PostProgress(review,head,reviews.runTokenOf(review).orElseThrow(),1,0,due));
        assertEquals(1,count("SELECT count(*) FROM review_status WHERE review_id=? AND post_wait_reason='pacing'",review));
        waiting(id,"review_post_pacing");
        assertEquals(due,resource.get(id).postNextAttemptAt());
        WorkItemListParams params = new WorkItemListParams();
        params.repo = repository.toString();
        WorkItemResource.View listed = resource.list(params).items().stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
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
        try(NoticeTap tap=NoticeTap.listen()) {
            java.time.Duration quiet=java.time.Duration.ofMillis(300);
            tap.drain(quiet);
            execute("UPDATE review_status SET post_resume_at=post_resume_at+interval '1 minute' WHERE review_id=?",review);
            assertTrue(tap.drain(quiet).contains(id));
        }
        WorkItemResource.View changed=resource.get(id);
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
        dev.codespire.contract.command.ActionCommand.PostComments post=new dev.codespire.contract.command.ActionCommand.PostComments(review,ReviewIds.parse(review).repo(),901,head,
                new ReviewResult(List.of(),"TEST-private-summary",ModelUsage.of("TEST-model",1,1)),null).withRunToken(token);
        String json=mapper.writerFor(dev.codespire.contract.command.ActionCommand.class).writeValueAsString(post);
        execute("UPDATE review_status SET status='failed',post_state='failed' WHERE review_id=?",review);
        try(java.sql.Connection c=dataSource.getConnection();java.sql.PreparedStatement ps=c.prepareStatement(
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
        execute("UPDATE review_status SET pr_state='DECLINED' WHERE review_id=?",review);
        assertEquals("review_post_unavailable",resource.get(id).reason());
        execute("UPDATE review_status SET pr_state='OPEN', retry_at=now() WHERE review_id=?",review);
        assertEquals("review_post_unavailable",resource.get(id).reason());
        execute("UPDATE review_status SET retry_at=NULL WHERE review_id=?",review);
        waiting(id,"review_post_failed");
        WorkItemResource.View view=resource.get(id);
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

}
