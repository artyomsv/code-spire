package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.ChangeType;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pull request diff GitHub will not make in one call (over 300 files, or over 20,000 lines), read as the paged
 * file list instead. Against a WireMock GitHub; the 406 is the status this adapter already treats as that refusal.
 */
class GitHubPagedDiffTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String PR = "/repos/TEST-owner/TEST-repo/pulls/42";
    private static final String FILES = PR + "/files";
    private static final String DIFF_MEDIA = "application/vnd.github.diff";
    private static final String JSON_MEDIA = "application/vnd.github+json";
    private static final String PATCH = "@@ -1,2 +1,2 @@\n keep\n-old\n+new";
    private static final ObjectMapper JSON = new ObjectMapper();

    private static WireMockServer server;
    private static GitHubDiffSource diffSource;

    @BeforeAll
    static void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        diffSource = new GitHubDiffSource(new GitHubClient(
                new GitHubConfig("http://localhost:" + server.port(), "test-token", "test-secret"), JSON));
    }

    @AfterAll
    static void stop() {
        server.stop();
    }

    @BeforeEach
    void reset() {
        server.resetAll();
    }

    @Test
    void aRefusedDiffIsReadInPagesOfOneHundred() {
        refuseTheOneCallDiff();
        pullRequestChanges(305);
        page(1, modifiedFiles(0, 100));
        page(2, modifiedFiles(100, 100));
        page(3, modifiedFiles(200, 100));
        page(4, modifiedFiles(300, 5));

        Diff diff = diffSource.fetchDiff(REPO, 42, "TEST-head");

        assertEquals(305, diff.files().size());
        assertEquals("src/File0.java", diff.files().getFirst().newPath());
        assertEquals("src/File304.java", diff.files().getLast().newPath());
        assertEquals("TEST-head", diff.headCommit());
        assertFalse(diff.truncated());
        // A short page is the last one: no fifth read.
        server.verify(4, getRequestedFor(urlPathEqualTo(FILES)));
    }

    @Test
    void aFullLastPageIsFollowedByOneEmptyRead() {
        refuseTheOneCallDiff();
        pullRequestChanges(100);
        page(1, modifiedFiles(0, 100));
        page(2, JSON.createArrayNode());

        assertEquals(100, diffSource.fetchDiff(REPO, 42, "TEST-head").files().size());
    }

    @Test
    void aDiffGitHubCanGenerateMakesNoFilesCall() {
        server.stubFor(get(urlEqualTo(PR)).withHeader("Accept", equalTo(DIFF_MEDIA))
                .willReturn(aResponse().withBody("diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n" + PATCH
                        + "\n")));

        Diff diff = diffSource.fetchDiff(REPO, 42, "TEST-head");

        assertEquals(1, diff.files().size());
        server.verify(0, getRequestedFor(urlPathEqualTo(FILES)));
        server.verify(0, getRequestedFor(urlEqualTo(PR)).withHeader("Accept", equalTo(JSON_MEDIA)));
    }

    /** GitHub answers the same 406 for a diff over 20,000 lines; the fallback keys on the status, not on a count. */
    @Test
    void aLineCountRefusalIsReadInPagesToo() {
        refuseTheOneCallDiff();
        pullRequestChanges(2);
        page(1, modifiedFiles(0, 2));

        assertEquals(2, diffSource.fetchDiff(REPO, 42, "TEST-head").files().size());
    }

    @Test
    void anotherFailureOfTheOneCallDiffIsNotReadInPages() {
        server.stubFor(get(urlEqualTo(PR)).withHeader("Accept", equalTo(DIFF_MEDIA))
                .willReturn(aResponse().withStatus(404)));

        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "TEST-gone"));

        assertTrue(e.isNotFound());
        server.verify(0, getRequestedFor(urlPathEqualTo(FILES)));
    }

    /** The pull request that started this: 305 renames, each with no patch and no changed line. */
    @Test
    void aPureRenameHasNoHunksAndDoesNotTruncate() {
        refuseTheOneCallDiff();
        pullRequestChanges(1);
        ArrayNode files = JSON.createArrayNode();
        files.add(file("src/NewName.java", "renamed", 0, null).put("previous_filename", "src/OldName.java"));
        page(1, files);

        Diff diff = diffSource.fetchDiff(REPO, 42, "TEST-head");

        FilePatch renamed = diff.files().getFirst();
        assertEquals(ChangeType.RENAMED, renamed.change());
        assertEquals("src/OldName.java", renamed.oldPath());
        assertEquals("src/NewName.java", renamed.newPath());
        assertTrue(renamed.hunks().isEmpty());
        assertFalse(renamed.tooLarge());
        assertFalse(diff.truncated());
    }

    @Test
    void aFileWithChangesButNoPatchIsTooLargeAndTruncates() {
        refuseTheOneCallDiff();
        pullRequestChanges(2);
        ArrayNode files = JSON.createArrayNode();
        files.add(file("src/Small.java", "modified", 2, PATCH));
        files.add(file("src/Huge.java", "modified", 4200, null));
        page(1, files);

        Diff diff = diffSource.fetchDiff(REPO, 42, "TEST-head");

        assertFalse(diff.files().get(0).tooLarge());
        assertTrue(diff.files().get(1).tooLarge());
        assertTrue(diff.truncated());
    }

    /** A patch the parser reads no hunk from, with lines changed, is a file not seen: never "nothing changed". */
    @Test
    void aPatchThatDoesNotParseIsTooLargeAndTruncates() {
        refuseTheOneCallDiff();
        pullRequestChanges(1);
        ArrayNode files = JSON.createArrayNode();
        files.add(file("src/Odd.java", "modified", 3, "TEST not a hunk"));
        page(1, files);

        Diff diff = diffSource.fetchDiff(REPO, 42, "TEST-head");

        assertTrue(diff.files().getFirst().tooLarge());
        assertTrue(diff.truncated());
    }

    @Test
    void aBinaryFileWithNoChangesDoesNotTruncate() {
        refuseTheOneCallDiff();
        pullRequestChanges(1);
        ArrayNode files = JSON.createArrayNode();
        files.add(file("img/logo.png", "modified", 0, null));
        page(1, files);

        Diff diff = diffSource.fetchDiff(REPO, 42, "TEST-head");

        assertFalse(diff.files().getFirst().tooLarge());
        assertFalse(diff.truncated());
    }

    @Test
    void anAddedADeletedAndAModifiedFileKeepTheirKind() {
        refuseTheOneCallDiff();
        pullRequestChanges(3);
        ArrayNode files = JSON.createArrayNode();
        files.add(file("src/Added.java", "added", 1, "@@ -0,0 +1 @@\n+first"));
        files.add(file("src/Removed.java", "removed", 1, "@@ -1 +0,0 @@\n-last"));
        files.add(file("src/Changed.java", "modified", 2, PATCH));
        page(1, files);

        Diff diff = diffSource.fetchDiff(REPO, 42, "TEST-head");

        FilePatch added = diff.files().get(0);
        assertEquals(ChangeType.ADDED, added.change());
        assertNull(added.oldPath());
        assertEquals("src/Added.java", added.newPath());
        assertEquals(1, added.hunks().getFirst().lines().getFirst().newLine().intValue());

        FilePatch removed = diff.files().get(1);
        assertEquals(ChangeType.DELETED, removed.change());
        assertEquals("src/Removed.java", removed.oldPath());
        assertNull(removed.newPath());

        FilePatch changed = diff.files().get(2);
        assertEquals(ChangeType.MODIFIED, changed.change());
        assertEquals("src/Changed.java", changed.oldPath());
        assertEquals(3, changed.hunks().getFirst().lines().size());
        assertEquals("java", changed.language());
    }

    /** Paths come from the entry's fields, so no path needs quoting; a patch has no final newline of its own. */
    @Test
    void aPatchWithNoFinalNewlineAndAnAwkwardPathParse() {
        refuseTheOneCallDiff();
        pullRequestChanges(2);
        ArrayNode files = JSON.createArrayNode();
        files.add(file("docs/read me b/notes \"v2\".md", "modified", 2, PATCH));
        files.add(file("src/Next.java", "modified", 2, PATCH));
        page(1, files);

        Diff diff = diffSource.fetchDiff(REPO, 42, "TEST-head");

        assertEquals(2, diff.files().size());
        assertEquals("docs/read me b/notes \"v2\".md", diff.files().get(0).newPath());
        assertEquals(3, diff.files().get(0).hunks().getFirst().lines().size());
        assertEquals("new", diff.files().get(0).hunks().getFirst().lines().getLast().content());
        assertEquals("src/Next.java", diff.files().get(1).newPath());
    }

    /** Past 3,000 files the list just ends, so the first 3,000 must never be reviewed as the whole change. */
    @Test
    void moreFilesThanGitHubServesIsTooLarge() {
        refuseTheOneCallDiff();
        pullRequestChanges(3001);

        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "TEST-head"));

        assertTrue(e.isDiffTooLarge());
        server.verify(0, getRequestedFor(urlPathEqualTo(FILES)));
    }

    /** The ceiling itself is read: only a count above it is refused before any page. */
    @Test
    void exactlyTheFilesGitHubServesAreRead() {
        refuseTheOneCallDiff();
        pullRequestChanges(3000);
        page(1, modifiedFiles(0, 1));

        assertEquals(1, diffSource.fetchDiff(REPO, 42, "TEST-head").files().size());
    }

    /**
     * A push between two pages shifts the later ones: one file comes twice and one never comes. The count read is
     * then right and the set is not, so only distinct paths against the pull request's own count can tell.
     */
    @Test
    void aFileReadTwiceInPlaceOfAnotherTruncates() {
        refuseTheOneCallDiff();
        pullRequestChanges(3);
        ArrayNode files = modifiedFiles(0, 2);
        files.add(file("src/File1.java", "modified", 2, PATCH));
        page(1, files);

        Diff diff = diffSource.fetchDiff(REPO, 42, "TEST-head");

        assertEquals(3, diff.files().size());
        assertTrue(diff.truncated());
    }

    @Test
    void fewerFilesThanThePullRequestCountsTruncates() {
        refuseTheOneCallDiff();
        pullRequestChanges(3);
        page(1, modifiedFiles(0, 2));

        assertTrue(diffSource.fetchDiff(REPO, 42, "TEST-head").truncated());
    }

    @Test
    void moreFilesThanThePullRequestCountsTruncates() {
        refuseTheOneCallDiff();
        pullRequestChanges(2);
        page(1, modifiedFiles(0, 3));

        assertTrue(diffSource.fetchDiff(REPO, 42, "TEST-head").truncated());
    }

    private static void refuseTheOneCallDiff() {
        server.stubFor(get(urlEqualTo(PR)).withHeader("Accept", equalTo(DIFF_MEDIA))
                .willReturn(aResponse().withStatus(406)));
    }

    private static void pullRequestChanges(int changedFiles) {
        server.stubFor(get(urlEqualTo(PR)).withHeader("Accept", equalTo(JSON_MEDIA))
                .willReturn(aResponse().withHeader("Content-Type", "application/json")
                        .withBody("{\"number\":42,\"changed_files\":" + changedFiles + "}")));
    }

    private static void page(int number, ArrayNode entries) {
        server.stubFor(get(urlEqualTo(FILES + "?per_page=100&page=" + number))
                .willReturn(aResponse().withHeader("Content-Type", "application/json")
                        .withBody(entries.toString())));
    }

    private static ArrayNode modifiedFiles(int from, int count) {
        ArrayNode files = JSON.createArrayNode();
        for (int i = from; i < from + count; i++) {
            files.add(file("src/File" + i + ".java", "modified", 2, PATCH));
        }
        return files;
    }

    /** One entry of the file list; a null patch is a patch GitHub left out. */
    private static ObjectNode file(String path, String status, int changes, String patch) {
        ObjectNode entry = JSON.createObjectNode().put("filename", path).put("status", status)
                .put("changes", changes);
        if (patch != null) {
            entry.put("patch", patch);
        }
        return entry;
    }
}
