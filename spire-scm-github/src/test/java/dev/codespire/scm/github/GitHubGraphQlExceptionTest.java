package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GitHub sends a GraphQL refusal with HTTP 200, so callers that know no provider must still see it as one. */
class GitHubGraphQlExceptionTest {

    private static GitHubGraphQlException with(String errors) throws Exception {
        return new GitHubGraphQlException("/graphql",
                new ObjectMapper().readTree("{\"data\":{\"TEST\":1},\"errors\":[" + errors + "]}"));
    }

    /** What was answered beside a field counts only when every error is at that field or below it. */
    @Test
    void theDataBesideAFieldIsGivenWhenNoErrorIsElsewhere() throws Exception {
        List<String> field = List.of("repository", "object");
        String below = "{\"path\":[\"repository\",\"object\",\"statusCheckRollup\",0]}";
        assertEquals(1, with(below + ",{\"path\":[\"repository\",\"object\"]}").dataBeside(field).orElseThrow()
                .path("TEST").asInt());
        assertTrue(with(below + ",{\"path\":[\"repository\",\"pullRequest\",\"merged\"]}").dataBeside(field).isEmpty());
        assertTrue(with(below + ",{\"path\":[\"repository\"]}").dataBeside(field).isEmpty());
        assertTrue(with(below + ",{\"type\":\"RATE_LIMITED\"}").dataBeside(field).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"FORBIDDEN\"}", "{\"type\":\"INSUFFICIENT_SCOPES\"}"})
    void aRefusalLasts(String errors) throws Exception {
        assertEquals(200, with(errors).status());
        assertTrue(with(errors).isLastingRefusal());
    }

    @Test
    void aFaultOrARateLimitDoesNot() throws Exception {
        assertFalse(with("{\"type\":\"RATE_LIMITED\"}").isLastingRefusal());
        assertFalse(with("{\"message\":\"TEST fault\"}").isLastingRefusal());
        assertFalse(with("{\"type\":\"FORBIDDEN\"},{\"message\":\"TEST fault\"}").isLastingRefusal());
    }
}
