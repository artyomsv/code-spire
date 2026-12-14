package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.node.ArrayNode;
import dev.codespire.contract.scm.ChangeType;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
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
import static dev.codespire.scm.github.PagedDiffGitHub.DIFF_MEDIA;
import static dev.codespire.scm.github.PagedDiffGitHub.FILES;
import static dev.codespire.scm.github.PagedDiffGitHub.JSON_MEDIA;
import static dev.codespire.scm.github.PagedDiffGitHub.PATCH;
import static dev.codespire.scm.github.PagedDiffGitHub.PR;
import static dev.codespire.scm.github.PagedDiffGitHub.file;
import static dev.codespire.scm.github.PagedDiffGitHub.modifiedFiles;
import static dev.codespire.scm.github.PagedDiffGitHub.noFiles;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pull request diff GitHub will not make in one call (over 300 files, or over 20,000 lines), read as the paged
 * file list instead: when the fallback runs, how it pages, and how each entry becomes a file. Against a WireMock
 * GitHub; the 406 is the status this adapter already treats as that refusal. Whether the pages read are the whole
 * pull request is {@link GitHubPagedDiffConsistencyTest}.
 */
class GitHubPagedDiffTest {

    private static PagedDiffGitHub github;

    @BeforeAll
    static void start() {
        github = new PagedDiffGitHub();
    }

    @AfterAll
    static void stop() {
        github.stop();
    }

    @BeforeEach
    void reset() {
        github.reset();
    }

    @Test
    void aRefusedDiffIsReadInPagesOfOneHundred() {
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(305);
        github.page(1, modifiedFiles(0, 100));
        github.page(2, modifiedFiles(100, 100));
        github.page(3, modifiedFiles(200, 100));
        github.page(4, modifiedFiles(300, 5));

        Diff diff = github.fetchDiff("TEST-head");

        assertEquals(305, diff.files().size());
        assertEquals("src/File0.java", diff.files().getFirst().newPath());
        assertEquals("src/File304.java", diff.files().getLast().newPath());
        assertEquals("TEST-head", diff.headCommit());
        assertFalse(diff.truncated());
        // A short page is the last one: no fifth read.
        github.server.verify(4, getRequestedFor(urlPathEqualTo(FILES)));
    }

    @Test
    void aFullLastPageIsFollowedByOneEmptyRead() {
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(100);
        github.page(1, modifiedFiles(0, 100));
        github.page(2, noFiles());

        assertEquals(100, github.fetchDiff("TEST-head").files().size());
        github.server.verify(2, getRequestedFor(urlPathEqualTo(FILES)));
    }

    @Test
    void aDiffGitHubCanGenerateMakesNoFilesCall() {
        github.server.stubFor(get(urlEqualTo(PR)).withHeader("Accept", equalTo(DIFF_MEDIA))
                .willReturn(aResponse().withBody("diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n" + PATCH
                        + "\n")));

        Diff diff = github.fetchDiff("TEST-head");

        assertEquals(1, diff.files().size());
        github.server.verify(0, getRequestedFor(urlPathEqualTo(FILES)));
        github.server.verify(0, getRequestedFor(urlEqualTo(PR)).withHeader("Accept", equalTo(JSON_MEDIA)));
    }

    /** GitHub answers the same 406 for a diff over 20,000 lines; the fallback keys on the status, not on a count. */
    @Test
    void aLineCountRefusalIsReadInPagesToo() {
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(2);
        github.page(1, modifiedFiles(0, 2));

        assertEquals(2, github.fetchDiff("TEST-head").files().size());
    }

    @Test
    void anotherFailureOfTheOneCallDiffIsNotReadInPages() {
        github.server.stubFor(get(urlEqualTo(PR)).withHeader("Accept", equalTo(DIFF_MEDIA))
                .willReturn(aResponse().withStatus(404)));

        GitHubApiException e = assertThrows(GitHubApiException.class, () -> github.fetchDiff("TEST-gone"));

        assertTrue(e.isNotFound());
        github.server.verify(0, getRequestedFor(urlPathEqualTo(FILES)));
    }

    /** The pull request that started this: 305 renames, each with no patch and no changed line. */
    @Test
    void aPureRenameHasNoHunksAndDoesNotTruncate() {
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(1);
        ArrayNode files = noFiles();
        files.add(file("src/NewName.java", "renamed", 0, null).put("previous_filename", "src/OldName.java"));
        github.page(1, files);

        Diff diff = github.fetchDiff("TEST-head");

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
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(2);
        ArrayNode files = noFiles();
        files.add(file("src/Small.java", "modified", 2, PATCH));
        files.add(file("src/Huge.java", "modified", 4200, null));
        github.page(1, files);

        Diff diff = github.fetchDiff("TEST-head");

        assertFalse(diff.files().get(0).tooLarge());
        assertTrue(diff.files().get(1).tooLarge());
        assertTrue(diff.truncated());
    }

    /** A patch the parser reads no hunk from, with lines changed, is a file not seen: never "nothing changed". */
    @Test
    void aPatchThatDoesNotParseIsTooLargeAndTruncates() {
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(1);
        ArrayNode files = noFiles();
        files.add(file("src/Odd.java", "modified", 3, "TEST not a hunk"));
        github.page(1, files);

        Diff diff = github.fetchDiff("TEST-head");

        assertTrue(diff.files().getFirst().tooLarge());
        assertTrue(diff.truncated());
    }

    @Test
    void aBinaryFileWithNoChangesDoesNotTruncate() {
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(1);
        ArrayNode files = noFiles();
        files.add(file("img/logo.png", "modified", 0, null));
        github.page(1, files);

        Diff diff = github.fetchDiff("TEST-head");

        assertFalse(diff.files().getFirst().tooLarge());
        assertFalse(diff.truncated());
    }

    @Test
    void anAddedADeletedAndAModifiedFileKeepTheirKind() {
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(3);
        ArrayNode files = noFiles();
        files.add(file("src/Added.java", "added", 1, "@@ -0,0 +1 @@\n+first"));
        files.add(file("src/Removed.java", "removed", 1, "@@ -1 +0,0 @@\n-last"));
        files.add(file("src/Changed.java", "modified", 2, PATCH));
        github.page(1, files);

        Diff diff = github.fetchDiff("TEST-head");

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
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(2);
        ArrayNode files = noFiles();
        files.add(file("docs/read me b/notes \"v2\".md", "modified", 2, PATCH));
        files.add(file("src/Next.java", "modified", 2, PATCH));
        github.page(1, files);

        Diff diff = github.fetchDiff("TEST-head");

        assertEquals(2, diff.files().size());
        assertEquals("docs/read me b/notes \"v2\".md", diff.files().get(0).newPath());
        assertEquals(3, diff.files().get(0).hunks().getFirst().lines().size());
        assertEquals("new", diff.files().get(0).hunks().getFirst().lines().getLast().content());
        assertEquals("src/Next.java", diff.files().get(1).newPath());
    }

    /** Past 3,000 files the list just ends, so the first 3,000 must never be reviewed as the whole change. */
    @Test
    void moreFilesThanGitHubServesIsTooLarge() {
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(3001);

        GitHubApiException e = assertThrows(GitHubApiException.class, () -> github.fetchDiff("TEST-head"));

        assertTrue(e.isDiffTooLarge());
        github.server.verify(0, getRequestedFor(urlPathEqualTo(FILES)));
    }

    /** The ceiling itself is read: only a count above it is refused before any page. */
    @Test
    void exactlyTheFilesGitHubServesAreRead() {
        github.refuseTheOneCallDiff();
        github.pullRequestChanges(3000);
        github.page(1, modifiedFiles(0, 1));

        assertEquals(1, github.fetchDiff("TEST-head").files().size());
    }
}
