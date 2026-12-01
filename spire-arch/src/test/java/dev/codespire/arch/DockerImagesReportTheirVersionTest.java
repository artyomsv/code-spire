package dev.codespire.arch;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A service image must log the version it is published as.
 *
 * <p>Quarkus logs {@code quarkus.application.version} at startup, which defaults to the Gradle
 * project version. That was hard-coded to {@code 0.1.0-SNAPSHOT} and nothing passed the release
 * version into the image build, so {@code ghcr.io/artyomsv/spire-run-worker:0.2.0} logged
 * "spire-run-worker 0.1.0-SNAPSHOT on JVM" on spired.dev (2026-12-01), and so did every service.
 *
 * <p>Three links, and each alone is inert:
 *
 * <ul>
 *   <li><b>The root Dockerfile's build {@code RUN} passes {@code -PspireVersion} from the
 *       {@code SPIRE_VERSION} build arg,</b> declared before that RUN.</li>
 *   <li><b>The dependencies {@code RUN} does not see it.</b> Neither referenced nor declared before
 *       it, so the dependency layer is the same for every version and survives a release.</li>
 *   <li><b>Every publishing workflow sends {@code SPIRE_VERSION} to each image built from the root
 *       Dockerfile,</b> from a variable a step writes to {@code $GITHUB_ENV}, and to no other image
 *       (an unconsumed build arg warns on every build).</li>
 * </ul>
 */
class DockerImagesReportTheirVersionTest {

    private static final String ARG = "SPIRE_VERSION";

    private static final String PROPERTY = "-PspireVersion=${" + ARG + "}";

    /** The one build-args line that sends the version, gated on the entries that build the root Dockerfile. */
    private static final Pattern SENDS_VERSION = Pattern.compile(
            "\\$\\{\\{ matrix\\.service && format\\('" + ARG + "=\\{0\\}', env\\.(?<var>\\w+)\\) \\|\\| '' }}");

    private static final Pattern SERVICE_FIELD = Pattern.compile("^ +service: (?<value>.*)$", Pattern.MULTILINE);

    @Test
    void theRootDockerfileBuildsWithTheVersionAndResolvesDependenciesWithout() throws IOException {
        List<String> instructions = DockerBuildSources.logicalInstructions(RootBuild.read("Dockerfile"));

        int dependencies = indexOf(instructions, "RUN ./gradlew", ":dependencies");
        int build = indexOf(instructions, "RUN ./gradlew", ":build");
        int declared = indexOf(instructions, "ARG " + ARG, "");
        assertTrue(dependencies >= 0, "no `RUN ./gradlew … :dependencies` found in the root Dockerfile; "
                + "the parser and the Dockerfile disagree about its shape");
        assertTrue(build >= 0, "no `RUN ./gradlew … :build` found in the root Dockerfile; "
                + "the parser and the Dockerfile disagree about its shape");

        assertTrue(instructions.get(build).contains(PROPERTY),
                "the root Dockerfile's build RUN does not pass " + PROPERTY + ", so every service logs "
                        + "build.gradle.kts's default version whatever tag it is published under. Found: "
                        + instructions.get(build));
        assertTrue(declared >= 0 && declared < build,
                "the root Dockerfile does not declare `ARG " + ARG + "` before its build RUN, so "
                        + PROPERTY + " expands to nothing and the build arg the workflows send is unused");

        assertFalse(instructions.get(dependencies).contains(ARG),
                "the dependencies RUN references " + ARG + ", so its layer is keyed on the version and "
                        + "every release resolves every dependency again");
        assertTrue(declared > dependencies,
                "`ARG " + ARG + "` is declared before the dependencies RUN. Declare it after, next to "
                        + "the build RUN, so the dependency layer cannot depend on the version.");
    }

    @Test
    void everyPublishingWorkflowSendsTheVersionToEveryServiceImage() throws IOException {
        Path rootDockerfile = RootBuild.repoRoot().resolve("Dockerfile").normalize();
        List<String> wrong = new ArrayList<>();
        int serviceImages = 0;

        for (String workflowPath : DockerBuildSources.PUBLISHING_WORKFLOWS) {
            String workflow = RootBuild.read(workflowPath);

            Matcher sends = SENDS_VERSION.matcher(workflow);
            if (!sends.find()) {
                wrong.add(workflowPath + " sends no `" + ARG + "` build arg from an env variable, gated on "
                        + "matrix.service, so its service images log 0.1.0-SNAPSHOT");
            } else if (!workflow.contains("echo \"" + sends.group("var") + "=")
                    || !workflow.contains(">> \"$GITHUB_ENV\"")) {
                wrong.add(workflowPath + " sends " + ARG + " from env." + sends.group("var")
                        + ", which no step writes to $GITHUB_ENV, so the value is empty");
            }

            for (Map.Entry<String, Path> image : DockerBuildSources.builtImages(workflowPath).entrySet()) {
                boolean root = image.getValue().equals(rootDockerfile);
                boolean hasService = hasService(DockerBuildSources.entryBody(workflow, image.getKey()));
                if (root) {
                    serviceImages++;
                }
                if (root && !hasService) {
                    wrong.add(workflowPath + ": " + image.getKey() + " builds the root Dockerfile but sets "
                            + "no service, so it is sent no " + ARG);
                } else if (!root && hasService) {
                    wrong.add(workflowPath + ": " + image.getKey() + " sets a service but does not build "
                            + "the root Dockerfile, so it is sent an " + ARG + " it never consumes");
                }
            }
        }

        assertTrue(serviceImages > 0, "no matrix entry builds the root Dockerfile; an empty answer "
                + "must never read as a pass");
        assertEquals(List.of(), wrong, "a publishing workflow does not stamp its version into the services");
    }

    private static boolean hasService(String entryBody) {
        Matcher service = SERVICE_FIELD.matcher(entryBody);
        if (!service.find()) {
            return false;
        }
        String value = service.group("value").trim();
        return !value.isEmpty() && !value.equals("''") && !value.equals("\"\"");
    }

    private static int indexOf(List<String> instructions, String prefix, String containing) {
        for (int i = 0; i < instructions.size(); i++) {
            String instruction = instructions.get(i);
            if (instruction.startsWith(prefix) && instruction.contains(containing)) {
                return i;
            }
        }
        return -1;
    }
}
