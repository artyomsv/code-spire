package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.GatherContext;
import dev.codespire.contract.event.IntegrationEvent.DiffFetched;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.CodeReferences;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.review.LinkSource;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Increment 4a's wire addition: {@code ruleFiles} on {@code DiffFetched}, {@code GatherContext} and
 * {@code ContextRequest}. A message from before it existed decodes with no rule files and still delivers its
 * {@code repoRules} as {@code .codespire}; every wither carries the list.
 */
class RuleFileWireTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final List<RuleFile> FILES = List.of(RuleFile.of(".codespire", "TEST main rules"),
            RuleFile.of(".codespire.d/java.md", "---\nblocking: true\n---\nTEST java rules"),
            RuleFile.notDelivered(".codespire.d/huge.md", "TEST over the limit"));

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void anOldDiffFetchedDecodesWithNoRuleFilesAndKeepsItsRepoRules() throws Exception {
        String legacy = """
                {"type":"DiffFetched","reviewId":"TEST-review","prId":7,"commit":"abc123","changedFiles":1,
                 "languages":["java"],"sizeBytes":10,"truncated":false,"references":[],"repoRules":"TEST rules"}""";

        DiffFetched back = (DiffFetched) mapper.readValue(legacy, IntegrationEvent.class);

        assertTrue(back.ruleFiles().isEmpty());
        assertEquals(List.of(RuleFile.of(".codespire", "TEST rules")), RuleFile.orLegacy(back.ruleFiles(), back.repoRules()));
    }

    @Test
    void anOldGatherContextDecodesWithNoRuleFiles() throws Exception {
        String legacy = """
                {"type":"GatherContext","reviewId":"TEST-review","repo":{"workspace":"TEST-WS","slug":"TEST-REPO"},
                 "prId":7,"commit":"abc123","references":[],"contextCredential":null,"scmType":"GITHUB",
                 "repoRules":"TEST rules"}""";

        GatherContext back = (GatherContext) mapper.readValue(legacy, ActionCommand.class);

        assertTrue(back.ruleFiles().isEmpty());
        assertEquals("TEST rules", back.repoRules());
    }

    @Test
    void ruleFilesRoundTripOnEveryRecord() throws Exception {
        DiffFetched fetched = diffFetched().withRuleFiles(FILES);
        assertEquals(fetched, mapper.readValue(mapper.writeValueAsString(fetched), IntegrationEvent.class));

        GatherContext gather = gather().withRuleFiles(FILES);
        assertEquals(gather, mapper.readValue(mapper.writeValueAsString(gather), ActionCommand.class));

        ContextRequest request = request().withRuleFiles(FILES);
        assertEquals(request, mapper.readValue(mapper.writeValueAsString(request), ContextRequest.class));
    }

    @Test
    void theRuleFileWitherKeepsEveryOtherComponent() {
        assertEquals(diffFetched(), diffFetched().withRuleFiles(FILES).withRuleFiles(List.of()));
        assertEquals(gather(), gather().withRuleFiles(FILES).withRuleFiles(List.of()));
        assertEquals(request(), request().withRuleFiles(FILES).withRuleFiles(List.of()));
    }

    @Test
    void theLinkSourceWitherKeepsTheRuleFiles() {
        LinkSource source = new LinkSource(LinkSource.Kind.COMMENT, "TEST-101", "TEST-maintainer", Set.of("TEST-1"));
        assertEquals(FILES, diffFetched().withRuleFiles(FILES).withLinkSources(List.of(source)).ruleFiles());
    }

    @Test
    void aRequestPrefersItsRuleFilesOverTheLegacyText() {
        assertEquals(FILES, request().withRuleFiles(FILES).rules());
        assertEquals(List.of(RuleFile.of(".codespire", "TEST legacy")), request().rules());
        assertFalse(FILES.get(2).delivered());
    }

    private static DiffFetched diffFetched() {
        return new DiffFetched("TEST-review", 7, "abc123", 1, List.of("java"), 10, false, Set.of(), "TEST legacy",
                CodeReferences.empty());
    }

    private static GatherContext gather() {
        return new GatherContext("TEST-review", REPO, 7, "abc123", Set.of(), null, ScmType.GITHUB, "TEST legacy",
                CodeReferences.empty());
    }

    private static ContextRequest request() {
        return new ContextRequest("TEST-review", REPO, 7, "abc123", Set.of(), Set.of(), ScmType.GITHUB, "TEST legacy",
                CodeReferences.empty());
    }
}
