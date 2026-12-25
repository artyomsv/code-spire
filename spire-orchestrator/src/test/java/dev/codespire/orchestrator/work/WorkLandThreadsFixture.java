package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import dev.codespire.contract.review.*;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.readmodel.LandThreads;
import dev.codespire.orchestrator.readmodel.LandThreads.Listed;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * An item whose posted review holds findings that do not block, each with an open thread of the bot, and GitHub's answers
 * about those threads (artyomsv/code-spire#655). GitHub answers the whole list, one thread by its node id, the replies and
 * the resolves; a thread read by its id already holds this attempt's reply, because nothing reads it before the reply.
 */
abstract class WorkLandThreadsFixture extends WorkLandFixture {
    static final String BOT="900777",PERSON="900123",LINK="https://forge.example.test/TEST-pull/901#7001";
    static final Listed LISTED=new Listed("7001","docs/TEST.md:3","MAJOR",false);
    @Inject ReviewThreadView reviewThreads;
    @Inject LandThreads landThreads;

    static Finding at(int line,Severity severity) {return new Finding("docs/TEST.md",new LineRange(line,line),severity,"TEST-finding",null);}

    @BeforeEach void aFindingThatDoesNotBlock() {
        reviewFindings=List.of(at(3,Severity.MAJOR));
        providers.update(reviewer,new ProviderInput("TEST-reviewer-"+UUID.randomUUID(),"github",forge.baseUrl(),"bearer",null,"TEST-reviewer-secret",
                BOT,true,List.of(),"TEST-reviewer",null,"REVIEWER"));
        for(String ref:List.of("7001","7003")) {
            forge.stubFor(resolveOf(ref).willReturn(okJson("{\"data\":{\"resolveReviewThread\":{\"thread\":{\"isResolved\":true}}}}")));
            forge.stubFor(post(urlPathEqualTo(pulls()+"/comments/"+ref+"/replies")).willReturn(aResponse().withStatus(201).withBody("{\"id\":7009}")));
        }
        threadSaid(comment(BOT,"TEST-comment"));
        branchAt(HEAD,204);merge(merged());
    }
    /** The thread is recorded for its finding before the item observes the review, as the posting of a review does. */
    @Override void reviewResult(String id) {
        super.reviewResult(id);
        int ref=7001;
        for(Finding finding:reviewFindings){reviewThreads.markFindingThread(review,new ThreadRef(""+ref),finding.path(),finding.range().startLine());ref+=2;}
    }
    /** The attempt's id is in its reply, and is known once the land is approved. */
    @Override void approve(String id) {
        super.approve(id);
        for(String ref:List.of("7001","7003"))nowSays(ref,comment(BOT,"TEST-comment"),comment(BOT,"TEST-reply "+markOf(id)));
    }
    String markOf(String id) {return "<!-- land-thread:"+store.load(id).progress().attemptId()+" -->";}

    // --- what GitHub answers ---
    MappingBuilder graphql(String part) {return post(urlPathEqualTo("/graphql")).withRequestBody(containing(part));}
    MappingBuilder resolveOf(String ref) {return graphql("resolveReviewThread").withRequestBody(containing("RT_"+ref));}
    static String comment(String author,String body) {return "{\"body\":\""+body+"\",\"author\":{\"databaseId\":"+author+"}}";}
    static String open(String ref,String... recent) {return node(ref,"\"isResolved\":false,\"resolvedBy\":null",recent);}
    static String resolved(String ref,String by) {return node(ref,"\"isResolved\":true,\"resolvedBy\":{\"databaseId\":"+by+"}");}
    private static String node(String ref,String state,String... recent) {
        return "{\"id\":\"RT_"+ref+"\","+state+",\"path\":\"docs/TEST.md\",\"line\":3,\"opened\":{\"nodes\":[{\"databaseId\":"+ref+",\"url\":\""+LINK
                +"\",\"author\":{\"databaseId\":"+BOT+"}}]},\"recent\":{\"nodes\":["+String.join(",",recent)+"]}}";
    }
    /** Every thread of the pull request, in the answer to the whole read. */
    void threadsAre(String... nodes) {
        forge.stubFor(graphql("reviewThreads(first").willReturn(okJson("{\"data\":{\"repository\":{\"pullRequest\":{\"reviewThreads\":"
                +"{\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":null},\"nodes\":["+String.join(",",nodes)+"]}}}}}")));
    }
    /** The one open thread, 7001, with {@code recent} as the end of its conversation. */
    void threadSaid(String... recent) {threadsAre(open("7001",recent));}
    /** The open thread as the read after the reply finds it. */
    void nowSays(String ref,String... recent) {
        forge.stubFor(graphql("node(id:").withRequestBody(containing("RT_"+ref)).willReturn(okJson("{\"data\":{\"node\":"+open(ref,recent)+"}}")));
    }
    /** Two findings, each with an open thread of the bot: 7001 on line 3 and 7003 on line 5. */
    void twoThreads() {
        reviewFindings=List.of(at(3,Severity.MAJOR),at(5,Severity.MAJOR));
        threadsAre(open("7001",comment(BOT,"TEST-comment")),open("7003",comment(BOT,"TEST-comment")));
    }
    void branchRequiresResolvedThreads() {
        forge.stubFor(get(urlPathEqualTo("/repos/"+scope+"/rules/branches/main")).willReturn(okJson(
                "[{\"type\":\"pull_request\",\"parameters\":{\"required_approving_review_count\":0,\"require_code_owner_review\":false,\"required_review_thread_resolution\":true}}]")));
        forge.stubFor(get(urlPathEqualTo("/repos/"+scope+"/branches/main")).willReturn(okJson("{\"protected\":true}")));
    }
    void graphqlIsDown() {forge.stubFor(post(urlPathEqualTo("/graphql")).willReturn(aResponse().withStatus(502)));}

    // --- what was sent ---
    int replies() {return replies("7001");}
    int replies(String ref) {return forge.countRequestsMatching(postRequestedFor(urlPathEqualTo(pulls()+"/comments/"+ref+"/replies")).build()).getCount();}
    int resolves() {return resolves("RT_");}
    int resolves(String thread) {
        return forge.countRequestsMatching(postRequestedFor(urlPathEqualTo("/graphql")).withRequestBody(containing("resolveReviewThread"))
                .withRequestBody(containing(thread)).build()).getCount();
    }

    /** Now, with a part of a microsecond that the database rounds up: the tests that reach a bound exactly start here. */
    static Instant roundedUpWhenStored() {return Instant.now().truncatedTo(ChronoUnit.MICROS).plusNanos(900);}
    /** The land waits for its threads: nothing merged, and the operator reads why. */
    void waitsForItsThreads(String id) throws Exception {
        assertEquals(0,merges());assertEquals("land_read_failed",effect(id,"reason"));
    }
}
