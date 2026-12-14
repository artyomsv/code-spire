package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.node.ArrayNode;
import dev.codespire.contract.scm.Diff;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static dev.codespire.scm.github.PagedDiffGitHub.PATCH;
import static dev.codespire.scm.github.PagedDiffGitHub.file;
import static dev.codespire.scm.github.PagedDiffGitHub.modifiedFiles;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pages of the file list are separate calls, each served from the pull request as it is at that moment. A push
 * between two of them shifts the later pages, so the files read are checked against the pull request's own
 * {@code changed_files}: a difference is a diff this reader did not see whole, and it must say so.
 */
class GitHubPagedDiffConsistencyTest {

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
        github.refuseTheOneCallDiff();
    }

    @Test
    void theFilesThePullRequestCountsAreAWholeDiff() {
        github.pullRequestChanges(3);
        github.page(1, modifiedFiles(0, 3));

        assertFalse(github.fetchDiff("TEST-head").truncated());
    }

    /** One file comes twice and one never comes: the count read is right and the set is not. */
    @Test
    void aFileReadTwiceInPlaceOfAnotherTruncates() {
        github.pullRequestChanges(3);
        ArrayNode files = modifiedFiles(0, 2);
        files.add(file("src/File1.java", "modified", 2, PATCH));
        github.page(1, files);

        Diff diff = github.fetchDiff("TEST-head");

        assertEquals(3, diff.files().size());
        assertTrue(diff.truncated());
    }

    @Test
    void fewerFilesThanThePullRequestCountsTruncates() {
        github.pullRequestChanges(3);
        github.page(1, modifiedFiles(0, 2));

        assertTrue(github.fetchDiff("TEST-head").truncated());
    }

    @Test
    void moreFilesThanThePullRequestCountsTruncates() {
        github.pullRequestChanges(2);
        github.page(1, modifiedFiles(0, 3));

        assertTrue(github.fetchDiff("TEST-head").truncated());
    }
}
