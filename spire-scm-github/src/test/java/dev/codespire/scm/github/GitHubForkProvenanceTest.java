package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A pull request's provenance from the webhook payload. Only positive evidence that head and base are the same
 * repository makes it trusted: a missing head repository (a deleted fork) is unknown, which every reader treats as
 * untrusted, so the review never reads its CI log or alerts (review of PR #493, security H-2).
 */
class GitHubForkProvenanceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void theSameRepositoryIsNotAFork() throws Exception {
        assertEquals(Boolean.FALSE, GitHubIngress.fromFork(pr("\"TEST-owner/TEST-repo\"", "\"TEST-owner/TEST-repo\"")));
    }

    @Test
    void anotherRepositoryIsAFork() throws Exception {
        assertEquals(Boolean.TRUE, GitHubIngress.fromFork(pr("\"TEST-forker/TEST-repo\"", "\"TEST-owner/TEST-repo\"")));
    }

    @Test
    void aDeletedHeadRepositoryIsUnknown() throws Exception {
        assertNull(GitHubIngress.fromFork(mapper.readTree("""
                {"head":{"ref":"feature/x","repo":null},"base":{"ref":"main","repo":{"full_name":"TEST-owner/TEST-repo"}}}""")));
        assertNull(GitHubIngress.fromFork(mapper.readTree("""
                {"head":{"ref":"feature/x"},"base":{"ref":"main","repo":{"full_name":"TEST-owner/TEST-repo"}}}""")));
    }

    @Test
    void aMissingBaseRepositoryIsUnknown() throws Exception {
        assertNull(GitHubIngress.fromFork(mapper.readTree("""
                {"head":{"repo":{"full_name":"TEST-owner/TEST-repo"}},"base":{"ref":"main"}}""")));
    }

    private JsonNode pr(String head, String base) throws Exception {
        return mapper.readTree("{\"head\":{\"repo\":{\"full_name\":" + head + "}},\"base\":{\"repo\":{\"full_name\":"
                + base + "}}}");
    }
}
