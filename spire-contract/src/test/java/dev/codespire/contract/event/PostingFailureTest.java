package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PostingFailureTest {
    @Test
    void progressAndFinalReceiptsRetainTheDispatchRevision() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        IntegrationEvent.PostProgress progress = new IntegrationEvent.PostProgress("review", "head", "run", 2, 7,
                java.time.Instant.parse("2026-12-24T12:00:00Z"), true);
        assertEquals("review", EventKeys.of(progress));
        IntegrationEvent.CommentsPosted posted = new IntegrationEvent.CommentsPosted("review", 1, "head", "review:7",
                java.util.List.of(), java.util.List.of()).withDispatchRevision(8).withRunToken("run");
        ReviewFailed failed = new ReviewFailed("review", "head", "post-comments", "error", true, 1)
                .withPostingLimit(true, 7200).withDispatchRevision(8).withRunToken("run").withLlmKeyId(null);
        assertEquals(failed, failed.withRun(2).withRun(null));
        assertEquals(2, failed.withRun(2).withPostingLimit(true, 1).withRunToken("other")
                .withDispatchRevision(9).run());
        assertEquals(failed, failed.withPosting("run", 7200));
        assertEquals(true, failed.contentCreationLimited());
        assertEquals(7200, failed.retryAfterSeconds());
        for (IntegrationEvent event : java.util.List.<IntegrationEvent>of(progress, posted, failed)) {
            assertEquals(event, mapper.readValue(mapper.writeValueAsBytes(event), IntegrationEvent.class));
        }
        assertEquals(8, posted.dispatchRevision());
        assertEquals(8, failed.dispatchRevision());
    }

    @Test
    void tokenSurvivesRebuildingAndOlderFailuresReadWithoutIt() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ReviewFailed older = new ReviewFailed("review", "head", "post-comments", "error", true, 1, true, "key");
        ReviewFailed tagged = older.withRunToken("run");
        assertEquals(tagged, tagged.withLlmKeyId("key"));
        ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(tagged));
        assertEquals(tagged, mapper.treeToValue(json, IntegrationEvent.class));
        assertEquals(tagged.withRun(2).withPosting("run", 42),
                new ReviewFailed("review", "head", "post-comments", "error", true, 1, true, "key", "run", 42, 2));
        json.remove("dispatchRevision");
        json.remove("contentCreationLimited");
        json.remove("retryAfterSeconds");
        json.remove("runToken");
        assertEquals(older, mapper.treeToValue(json, IntegrationEvent.class));
    }
}
