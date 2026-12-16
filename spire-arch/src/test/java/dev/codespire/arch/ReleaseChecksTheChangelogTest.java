package dev.codespire.arch;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A release publishes only a commit whose changelog records its version.
 *
 * <p>release.yml builds from the tagged commit, and the dashboard's "What's new" dialog reads the
 * {@code releases.json} bundled into that build. A tag on a commit the release-pr workflow never cut
 * would publish images whose dialog announces the previous release, and leave its fragments to be
 * announced under the next one. So the gate job runs {@code check-release} before it builds anything,
 * and the GitHub Release's body is the version's {@code CHANGELOG.md} section.
 */
class ReleaseChecksTheChangelogTest {

    @Test
    void gateRunsCheckReleaseBeforeTheFirstBuild() throws IOException {
        List<String> gate = WorkflowJobs.job(RootBuild.read(".github/workflows/release.yml"), "gate");

        int check = WorkflowJobs.indexOf(gate, "changelog.mjs check-release \"${GITHUB_REF_NAME#v}\"");
        int build = WorkflowJobs.indexOf(gate, "docker build");
        assertTrue(check >= 0, "release.yml's gate job never runs `changelog.mjs check-release` on the tag's version");
        assertTrue(build >= 0, "no `docker build` in release.yml's gate job; the test and the workflow disagree about its shape");
        assertTrue(check < build, "release.yml's gate job builds images before it checks the changelog");
    }

    @Test
    void releaseBodyComesFromTheChangelog() throws IOException {
        List<String> release = WorkflowJobs.job(RootBuild.read(".github/workflows/release.yml"), "github-release");

        int notes = WorkflowJobs.indexOf(release, "changelog.mjs section \"${GITHUB_REF_NAME#v}\" > dist/notes.md");
        int body = WorkflowJobs.indexOf(release, "body_path: dist/notes.md");
        assertTrue(notes >= 0, "release.yml's github-release job does not write the version's CHANGELOG.md section");
        assertTrue(body > notes, "the GitHub Release body is not the notes file written from CHANGELOG.md");
    }
}
