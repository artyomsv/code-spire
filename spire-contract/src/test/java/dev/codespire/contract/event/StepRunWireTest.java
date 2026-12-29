package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.command.ActionCommand.GatherContext;
import dev.codespire.contract.event.IntegrationEvent.ContextAssembled;
import dev.codespire.contract.event.IntegrationEvent.DiffFetched;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The review round on the steps before the model call (artyomsv/code-spire#783): it survives the wire and every later
 * wither, and a message from before it existed names none.
 */
class StepRunWireTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final int ROUND = 2;

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void carriesTheRoundOnBothCommands() throws Exception {
        FetchDiff fetch = new FetchDiff("TEST-review", REPO, 7, "abc123", null, true).withRun(ROUND);
        GatherContext gather = new GatherContext("TEST-review", REPO, 7, "abc123", Set.of(), null, null, null)
                .withRun(ROUND).withRuleFiles(List.of()).withCiContext(List.of());

        assertEquals(fetch, mapper.readValue(mapper.writeValueAsString(fetch), ActionCommand.class));
        assertEquals(ROUND, ((GatherContext) mapper.readValue(mapper.writeValueAsString(gather), ActionCommand.class)).run());
    }

    @Test
    void carriesTheRoundOnEveryResult() throws Exception {
        DiffFetched diff = new DiffFetched("TEST-review", 7, "abc123", 1, List.of(), 1, false, Set.of(), null)
                .withRun(ROUND).withRuleFiles(List.of()).withLinkSources(List.of()).withCiContext(List.of());
        ContextAssembled context = new ContextAssembled("TEST-review", 7, "abc123", null, Set.of(), Set.of()).withRun(ROUND);
        ReviewFailed failed = new ReviewFailed("TEST-review", "abc123", "generate", "TEST", true, 1)
                .withRun(ROUND).withLlmKeyId("TEST-key").withPosting(null, null);

        assertEquals(ROUND, ((DiffFetched) roundTrip(diff)).run());
        assertEquals(ROUND, ((ContextAssembled) roundTrip(context)).run());
        assertEquals(ROUND, ((ReviewFailed) roundTrip(failed)).run());
    }

    @Test
    void readsNoRoundFromAnOlderMessage() throws Exception {
        String older = """
                {"type":"ContextAssembled","reviewId":"TEST-review","prId":7,"commit":"abc123","contextRef":null,
                 "contributingSources":[],"missingSources":[]}""";

        assertNull(((ContextAssembled) mapper.readValue(older, IntegrationEvent.class)).run());
    }

    private IntegrationEvent roundTrip(IntegrationEvent event) throws Exception {
        return mapper.readValue(mapper.writeValueAsString(event), IntegrationEvent.class);
    }
}
