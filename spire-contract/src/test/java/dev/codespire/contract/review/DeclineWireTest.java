package dev.codespire.contract.review;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.FollowUpGenerated;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A decline rides nested inside wire records that {@code ContractSchemaSnapshotTest} does not reach (round-aware
 * re-review, slice 3): each new component must survive the bus, and a message from before it must read as none.
 */
class DeclineWireTest {

    private static final Decline DECLINE = new Decline(Decline.Source.REPLY, "TEST-actor-1", "TEST-handle");

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void aVerdictCarriesItsDecline() throws Exception {
        FindingVerdict verdict = new FindingVerdict("TEST-1", "src/A.java", 3, FindingVerdict.Status.ACKNOWLEDGED,
                "TEST note").withDecline(DECLINE);

        assertEquals(verdict, mapper.readValue(mapper.writeValueAsString(verdict), FindingVerdict.class));
    }

    @Test
    void aVerdictWithoutDeclineReadsAsNone() throws Exception {
        FindingVerdict legacy = mapper.readValue("""
                {"threadRef":"TEST-1","path":"src/A.java","line":3,"status":"ACKNOWLEDGED","note":"TEST note"}""",
                FindingVerdict.class);

        assertNull(legacy.decline());
    }

    @Test
    void aFollowUpCarriesItsDecision() throws Exception {
        FollowUpGenerated event = new FollowUpGenerated("TEST-review", new ThreadRef("TEST-1"), "TEST answer", null,
                "TEST-2", DECLINE);

        IntegrationEvent back = mapper.readValue(mapper.writerFor(IntegrationEvent.class).writeValueAsString(event),
                IntegrationEvent.class);

        assertEquals(event, back);
    }

    @Test
    void aFollowUpWithoutDecisionReadsAsNone() throws Exception {
        String json = mapper.writerFor(IntegrationEvent.class).writeValueAsString(
                new FollowUpGenerated("TEST-review", new ThreadRef("TEST-1"), "TEST answer", null, "TEST-2"));
        String legacy = json.replace(",\"decision\":null", "");
        assertTrue(!legacy.contains("decision"), legacy);

        FollowUpGenerated back = (FollowUpGenerated) mapper.readValue(legacy, IntegrationEvent.class);

        assertNull(back.decision());
    }

    @Test
    void aDecidedFindingCarriesItsThreadAndDecline() throws Exception {
        DecidedFinding decided = new DecidedFinding("TEST-1", "src/A.java", 3, Severity.MAJOR, "TEST message",
                FindingVerdict.Status.ACKNOWLEDGED, "TEST note", DECLINE);

        assertEquals(decided, mapper.readValue(mapper.writeValueAsString(decided), DecidedFinding.class));
    }

    @Test
    void aDecidedFindingWithoutThreadReadsAsNone() throws Exception {
        DecidedFinding legacy = mapper.readValue("""
                {"path":"src/A.java","line":3,"severity":"MAJOR","message":"TEST message","status":"ACKNOWLEDGED",
                "note":"TEST note"}""", DecidedFinding.class);

        assertNull(legacy.threadRef());
        assertNull(legacy.decline());
    }

    @Test
    void aPostCarriesTheDeclinedList() throws Exception {
        DecidedFinding decided = new DecidedFinding("TEST-1", "src/A.java", 3, Severity.MAJOR, "TEST message",
                FindingVerdict.Status.ACKNOWLEDGED, "TEST note", DECLINE);
        PostComments post = new PostComments("TEST-review", new RepoRef("TEST-owner", "TEST-repo"), 7L, "a".repeat(40),
                new ReviewResult(List.of(), "TEST summary", null), null).withDeclined(List.of(decided));

        PostComments back = (PostComments) mapper.readValue(
                mapper.writerFor(ActionCommand.class).writeValueAsString(post), ActionCommand.class);

        assertEquals(List.of(decided), back.declined());
        assertEquals(List.of(decided), post.withRunToken("TEST-run").withVerdictLabels(true).withSuppressedCount(1)
                .declined(), "every wither keeps the declined list");
    }

    @Test
    void aPostWithoutDeclinedReadsAsEmpty() throws Exception {
        String json = mapper.writerFor(ActionCommand.class).writeValueAsString(new PostComments("TEST-review",
                new RepoRef("TEST-owner", "TEST-repo"), 7L, "a".repeat(40),
                new ReviewResult(List.of(), "TEST summary", null), null));
        String legacy = json.replace(",\"declined\":[]", "");
        assertTrue(!legacy.contains("\"declined\""), legacy); // the result's "declinedMatched" stays

        PostComments back = (PostComments) mapper.readValue(legacy, ActionCommand.class);

        assertEquals(List.of(), back.declined());
    }
}
