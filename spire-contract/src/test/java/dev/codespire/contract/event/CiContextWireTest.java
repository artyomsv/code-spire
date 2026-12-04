package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.GatherContext;
import dev.codespire.contract.event.IntegrationEvent.DiffFetched;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.CodeReferences;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.review.LinkSource;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Increment 6a's wire additions: {@code ciContext} on {@code DiffFetched}, {@code GatherContext} and
 * {@code ContextRequest}, and {@code inputNotes} on {@code ReviewResult}. A message from before them decodes with
 * none, and every wither carries them.
 */
class CiContextWireTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final List<ContextItem> CI = List.of(
            new ContextItem(ContextItem.CI_CHECKS, "Checks on commit abc123", "- TEST-build: failure", null),
            new ContextItem(ContextItem.INPUT_NOT_READ, "Code scanning alerts", "TEST not read.", null));
    private static final List<RuleFile> FILES = List.of(RuleFile.of(".codespire", "TEST rules"));

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void anOldDiffFetchedAndGatherContextDecodeWithNoCiContext() throws Exception {
        DiffFetched fetched = (DiffFetched) mapper.readValue("""
                {"type":"DiffFetched","reviewId":"TEST-review","prId":7,"commit":"abc123","changedFiles":1,
                 "languages":["java"],"sizeBytes":10,"truncated":false,"references":[],"repoRules":null}""",
                IntegrationEvent.class);
        GatherContext gather = (GatherContext) mapper.readValue("""
                {"type":"GatherContext","reviewId":"TEST-review","repo":{"workspace":"TEST-WS","slug":"TEST-REPO"},
                 "prId":7,"commit":"abc123","references":[],"contextCredential":null,"scmType":"GITHUB"}""",
                ActionCommand.class);

        assertTrue(fetched.ciContext().isEmpty());
        assertTrue(gather.ciContext().isEmpty());
    }

    @Test
    void ciContextRoundTripsOnEveryRecord() throws Exception {
        DiffFetched fetched = diffFetched().withCiContext(CI);
        assertEquals(fetched, mapper.readValue(mapper.writeValueAsString(fetched), IntegrationEvent.class));

        GatherContext gather = gather().withCiContext(CI);
        assertEquals(gather, mapper.readValue(mapper.writeValueAsString(gather), ActionCommand.class));

        ContextRequest request = request().withCiContext(CI);
        assertEquals(request, mapper.readValue(mapper.writeValueAsString(request), ContextRequest.class));
    }

    /** The CLAUDE.md gotcha: a wither that re-lists the components drops the one it predates. */
    @Test
    void everyOtherWitherKeepsTheCiContext() {
        LinkSource source = new LinkSource(LinkSource.Kind.COMMENT, "TEST-101", "TEST-maintainer", Set.of("TEST-1"));
        assertEquals(CI, diffFetched().withCiContext(CI).withRuleFiles(FILES).ciContext());
        assertEquals(CI, diffFetched().withCiContext(CI).withLinkSources(List.of(source)).ciContext());
        assertEquals(CI, gather().withCiContext(CI).withRuleFiles(FILES).ciContext());
        assertEquals(CI, request().withCiContext(CI).withRuleFiles(FILES).ciContext());
        assertEquals(FILES, diffFetched().withRuleFiles(FILES).withCiContext(CI).ruleFiles());
        assertEquals(FILES, gather().withRuleFiles(FILES).withCiContext(CI).ruleFiles());
        assertEquals(FILES, request().withRuleFiles(FILES).withCiContext(CI).ruleFiles());
    }

    @Test
    void everyReviewResultWitherKeepsTheInputNotes() {
        List<String> notes = List.of("TEST the alerts were not read.");
        ReviewResult result = new ReviewResult(List.of(), "TEST", null).withInputNotes(notes);

        for (ReviewResult rebuilt : List.of(result.withRuleNotes(List.of("TEST rule")), result.withTruncated(true),
                result.withOmittedFiles(List.of("a")), result.withClippedInputs(List.of("diff")),
                result.withSummary("TEST other"), result.withFindings(List.of()))) {
            assertEquals(notes, rebuilt.inputNotes());
        }
        assertEquals(List.of("TEST rule"), result.withRuleNotes(List.of("TEST rule")).withInputNotes(notes).ruleNotes());
    }

    @Test
    void aCheckFailsOnlyOnAFailingConclusion() {
        for (String failing : List.of("failure", "timed_out", "startup_failure", "error")) {
            assertTrue(new CheckRun("TEST", failing, null).failed(), failing);
        }
        for (String other : List.of("success", "cancelled", "skipped", "neutral", "in_progress", "pending")) {
            assertFalse(new CheckRun("TEST", other, null).failed(), other);
        }
        assertFalse(new CheckRun("TEST", null, null).failed());
    }

    @Test
    void onlyTheThreeCiKindsAreCiKinds() {
        assertTrue(ContextItem.ciKind(CI.getFirst()));
        assertTrue(ContextItem.ciKind(new ContextItem(ContextItem.CI_LOG, "t", "b", null)));
        assertTrue(ContextItem.ciKind(new ContextItem(ContextItem.SCANNING_ALERT, "t", "b", null)));
        assertFalse(ContextItem.ciKind(CI.get(1)), "a note never reaches the model");
        assertFalse(ContextItem.ciKind(new ContextItem(ContextItem.RULE, "t", "b", null)));
    }

    private static DiffFetched diffFetched() {
        return new DiffFetched("TEST-review", 7, "abc123", 1, List.of("java"), 10, false, Set.of(), null,
                CodeReferences.empty());
    }

    private static GatherContext gather() {
        return new GatherContext("TEST-review", REPO, 7, "abc123", Set.of(), null, ScmType.GITHUB, null,
                CodeReferences.empty());
    }

    private static ContextRequest request() {
        return new ContextRequest("TEST-review", REPO, 7, "abc123", Set.of(), Set.of(), ScmType.GITHUB, null,
                CodeReferences.empty());
    }
}
