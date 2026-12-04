package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.CommentSink.ThreadResolution;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitLabReconciliationTest {

    private WireMockServer wireMock;
    private GitLabClient client;
    private final RepoRef repo = new RepoRef("ws", "repo");

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        client = new GitLabClient(new GitLabConfig(wireMock.baseUrl(), "test-token"),
                new ObjectMapper());
    }

    @AfterEach
    void stop() {
        wireMock.stop();
    }

    /**
     * The compare diff must PARSE, not merely look like a diff. This test used to assert only that
     * the text contained {@code ---}/{@code +++}/{@code @@} — all true of a string the shared parser
     * reads as zero files, because it keys on the {@code diff --git} line. That gap let the
     * incremental diff come back structurally empty on GitLab, which silently downgraded every
     * STILL_OPEN reconciliation verdict to UNCHANGED, so a partly-fixed finding got no reply.
     */
    @Test
    void compareSynthesizesADiffTheSharedParserCanRead() {
        wireMock.stubFor(get(urlEqualTo("/projects/ws%2Frepo/repository/compare?from=aaa&to=bbb"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"diffs":[{"old_path":"src/A.java","new_path":"src/A.java",
                                           "diff":"@@ -8,3 +8,3 @@\\n-x\\n+y\\n z\\n"}]}""")));

        String diff = new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb");

        assertTrue(diff.contains("diff --git a/src/A.java b/src/A.java"),
                "without this header the parser yields no files at all");
        List<FilePatch> parsed = UnifiedDiffParser.parse(diff);
        assertEquals(1, parsed.size(), "the incremental diff must parse to one changed file");
        assertEquals("src/A.java", parsed.getFirst().newPath());
        assertEquals(1, parsed.getFirst().hunks().size());
        // The OLD-side range is what downgradeUntouched tests a prior finding's line against.
        assertEquals(8, parsed.getFirst().hunks().getFirst().oldStart());
    }

    /** A file GitLab left out of the compare must not read as "unchanged": the compare is incomplete, so none. */
    @Test
    void aCompareWithATooLargeFileIsNoCompare() {
        stubCompare("""
                {"diffs":[{"old_path":"src/A.java","new_path":"src/A.java","diff":"@@ -1 +1 @@\\n-x\\n+y\\n"},
                          {"old_path":"src/Big.java","new_path":"src/Big.java","too_large":true,"diff":""}]}""");
        assertNull(new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"));
    }

    /** GitLab before 18.4 sends no flag: an oversized patch is just an empty diff on a changed file. */
    @Test
    void anUnflaggedEmptyDiffOnAChangedFileIsNoCompare() {
        stubCompare("""
                {"diffs":[{"old_path":"src/A.java","new_path":"src/A.java","diff":"@@ -1 +1 @@\\n-x\\n+y\\n"},
                          {"old_path":"src/Big.java","new_path":"src/Big.java","diff":""}]}""");
        assertNull(new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"));
    }

    /** A deletion has no new-side lines, so its empty diff leaves the compare complete. */
    @Test
    void aDeletionWithAnEmptyDiffStillCompares() {
        stubCompare("""
                {"diffs":[{"old_path":"src/A.java","new_path":"src/A.java","diff":"@@ -1 +1 @@\\n-x\\n+y\\n"},
                          {"old_path":"src/Gone.java","new_path":"src/Gone.java","deleted_file":true,"diff":""}]}""");
        assertEquals(2, UnifiedDiffParser.parse(new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"))
                .size());
    }

    /**
     * Before 18.4 an edited rename whose patch was pruned arrives unflagged with an empty diff, exactly like a pure
     * rename; the compare has no blob ids to tell them apart, so an empty rename is no compare.
     */
    @Test
    void anUnflaggedEmptyRenameIsNoCompare() {
        stubCompare("""
                {"diffs":[{"old_path":"src/Old.java","new_path":"src/New.java","renamed_file":true,"diff":""}]}""");
        assertNull(new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"));
    }

    /** A flagged rename with an empty diff was left out, not merely renamed. */
    @Test
    void aTooLargeRenameIsNoCompare() {
        stubCompare("""
                {"diffs":[{"old_path":"src/Old.java","new_path":"src/New.java","renamed_file":true,"too_large":true,
                           "diff":""}]}""");
        assertNull(new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"));
    }

    @Test
    void aCompareWithNoDiffListIsNoCompare() {
        stubCompare("""
                {"commits":[]}""");
        assertNull(new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"));
    }

    @Test
    void aCompareWithACollapsedFileIsNoCompare() {
        stubCompare("""
                {"diffs":[{"old_path":"src/A.java","new_path":"src/A.java","collapsed":true,"diff":""}]}""");
        assertNull(new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"));
    }

    /** A timed-out compare may list no files at all; that is not "nothing changed". */
    @Test
    void aCompareThatTimedOutIsNoCompare() {
        stubCompare("""
                {"compare_timeout":true,"diffs":[]}""");
        assertNull(new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"));
    }

    /** A collapsed flag on a file whose diff is present still compares: nothing was left out. */
    @Test
    void aCollapsedFileWithItsDiffStillCompares() {
        stubCompare("""
                {"diffs":[{"old_path":"src/A.java","new_path":"src/A.java","collapsed":true,
                           "diff":"@@ -1 +1 @@\\n-x\\n+y\\n"}]}""");
        assertEquals(1, UnifiedDiffParser.parse(new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"))
                .size());
    }

    private void stubCompare(String body) {
        wireMock.stubFor(get(urlEqualTo("/projects/ws%2Frepo/repository/compare?from=aaa&to=bbb"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(body)));
    }

    /** A rename in the incremental diff still has to parse — the header carries both paths. */
    @Test
    void compareCarriesRenameMarkersThroughToTheParser() {
        wireMock.stubFor(get(urlEqualTo("/projects/ws%2Frepo/repository/compare?from=aaa&to=bbb"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"diffs":[{"old_path":"src/Old.java","new_path":"src/New.java",
                                           "renamed_file":true,
                                           "diff":"@@ -1 +1 @@\\n-x\\n+y\\n"}]}""")));

        List<FilePatch> parsed = UnifiedDiffParser.parse(
                new GitLabDiffSource(client).fetchCompareDiff(repo, "aaa", "bbb"));

        assertEquals(1, parsed.size());
        assertEquals("src/Old.java", parsed.getFirst().oldPath());
        assertEquals("src/New.java", parsed.getFirst().newPath());
    }

    @Test
    void resolveThreadPutsResolvedTrueWhenUnresolved() {
        wireMock.stubFor(get(urlEqualTo("/projects/ws%2Frepo/merge_requests/1/discussions/d1"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"d1\",\"notes\":[{\"id\":5,\"resolvable\":true,\"resolved\":false}]}")));
        wireMock.stubFor(put(urlEqualTo("/projects/ws%2Frepo/merge_requests/1/discussions/d1"))
                .withRequestBody(equalToJson("{\"resolved\":true}"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"d1\"}")));
        assertEquals(ThreadResolution.RESOLVED_NOW,
                new GitLabCommentSink(client).resolveThread(repo, 1L, new ThreadRef("d1")));
    }

    @Test
    void resolveThreadOnANonResolvableThreadDegradesToReplyOnly() {
        // Only diff discussions are resolvable; a plain MR-note thread (the summary thread) has no
        // resolvable note. Reporting ALREADY_RESOLVED there would claim a resolve we never performed
        // AND suppress the reply, because the caller reads that status as "a human closed it".
        wireMock.stubFor(get(urlEqualTo("/projects/ws%2Frepo/merge_requests/1/discussions/d1"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"d1\",\"notes\":[{\"id\":5,\"resolvable\":false}]}")));

        assertEquals(ThreadResolution.UNSUPPORTED,
                new GitLabCommentSink(client).resolveThread(repo, 1L, new ThreadRef("d1")));
        assertTrue(wireMock.findAll(com.github.tomakehurst.wiremock.client.WireMock
                .putRequestedFor(urlEqualTo("/projects/ws%2Frepo/merge_requests/1/discussions/d1"))).isEmpty());
    }

    @Test
    void resolveThreadDetectsHumanResolution() {
        wireMock.stubFor(get(urlEqualTo("/projects/ws%2Frepo/merge_requests/1/discussions/d1"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"d1\",\"notes\":[{\"id\":5,\"resolvable\":true,\"resolved\":true}]}")));
        assertEquals(ThreadResolution.ALREADY_RESOLVED,
                new GitLabCommentSink(client).resolveThread(repo, 1L, new ThreadRef("d1")));
        assertTrue(wireMock.findAll(com.github.tomakehurst.wiremock.client.WireMock
                .putRequestedFor(urlEqualTo("/projects/ws%2Frepo/merge_requests/1/discussions/d1"))).isEmpty());
    }

    @Test
    void updateCommentPutsTheNoteBody() {
        wireMock.stubFor(put(urlEqualTo("/projects/ws%2Frepo/merge_requests/1/notes/7"))
                .withRequestBody(equalToJson("{\"body\":\"new body\"}"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":7}")));
        assertEquals("7", new GitLabCommentSink(client)
                .updateComment(repo, 1L, new ThreadRef("7"), "new body").commentId());
    }
}
