package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.event.IntegrationEvent.FoundClose;
import dev.codespire.contract.event.IntegrationEvent.PullRequestClosed;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Old and new services read each other's close during an update (artyomsv/code-spire#777). */
class PullRequestClosedWireTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");

    /** As the services read the bus: Quarkus leaves FAIL_ON_UNKNOWN_PROPERTIES off. */
    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** The event as it was before a read could find a close. */
    record Before(RepoRef repo, long prId, CloseReason reason) {
    }

    @Test
    void aFoundCloseKeepsWhatWasSeenAndHow() throws Exception {
        PullRequestClosed found = new PullRequestClosed(REPO, 7, CloseReason.MERGED, new FoundClose(41, "TEST-how"));
        assertEquals(found, mapper.readValue(mapper.writerFor(IntegrationEvent.class).writeValueAsString(found),
                IntegrationEvent.class));
    }

    @Test
    void aMessageFromBeforeIsAWebhooksClose() throws Exception {
        String old = "{\"type\":\"PullRequestClosed\",\"repo\":{\"workspace\":\"TEST-owner\",\"slug\":\"TEST-repo\"},"
                + "\"prId\":7,\"reason\":\"MERGED\"}";
        assertEquals(new PullRequestClosed(REPO, 7, CloseReason.MERGED), mapper.readValue(old, IntegrationEvent.class));
    }

    @Test
    void aServiceFromBeforeReadsAFoundClose() throws Exception {
        PullRequestClosed found = new PullRequestClosed(REPO, 7, CloseReason.DECLINED, new FoundClose(41, "TEST-how"));
        assertEquals(new Before(REPO, 7, CloseReason.DECLINED),
                mapper.readValue(mapper.writeValueAsString(found), Before.class));
    }
}
