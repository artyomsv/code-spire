package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PostingFailureTest {
    @Test
    void tokenSurvivesRebuildingAndOlderFailuresReadWithoutIt() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ReviewFailed older = new ReviewFailed("review", "head", "post-comments", "error", true, 1, true, "key");
        ReviewFailed tagged = older.withRunToken("run");
        assertEquals(tagged, tagged.withLlmKeyId("key"));
        ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(tagged));
        assertEquals(tagged, mapper.treeToValue(json, IntegrationEvent.class));
        json.remove("runToken");
        assertEquals(older, mapper.treeToValue(json, IntegrationEvent.class));
    }
}
