package dev.codespire.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The script that drains a run worker is in its image, and a change of it builds that image (artyomsv/code-spire#678).
 * The root Dockerfile makes all four services, so a script that the build context does not have breaks each of them.
 */
class DrainScriptIsInTheImageTest {

    private static final String SCRIPT = "deploy/run-worker/spire-drain.sh";

    private static final String COPY = "COPY --chmod=0755 " + SCRIPT + " /usr/local/bin/spire-drain";

    @Test
    void theDockerfileCopiesItExecutableBeforeItGivesUpRoot() throws IOException {
        List<String> lines = linesOf("Dockerfile");

        assertTrue(Files.exists(RootBuild.repoRoot().resolve(SCRIPT)));
        assertEquals(1, lines.stream().filter(COPY::equals).count(), "the Dockerfile has no line \"" + COPY + "\"");
        assertTrue(lines.indexOf(COPY) < lines.indexOf("USER 1001"), "the service's user cannot write to /usr/local/bin");
    }

    /** The last pattern that matches decides, and `deploy` matches the script. */
    @Test
    void theBuildContextHasIt() throws IOException {
        List<String> lines = linesOf(".dockerignore");

        assertTrue(lines.indexOf("!" + SCRIPT) > lines.indexOf("deploy"),
                ".dockerignore keeps the script out, so the COPY fails in every service image");
        assertTrue(lines.contains("deploy"), "guards the guard: without this line the order says nothing");
    }

    @Test
    void aChangeOfItBuildsTheImageOnAPullRequest() throws IOException {
        assertTrue(RootBuild.read(DockerBuildSources.DOCKER_WORKFLOW).contains("- 'deploy/run-worker/**'"));
    }

    private static List<String> linesOf(String file) throws IOException {
        return RootBuild.read(file).lines().map(String::strip).toList();
    }
}
