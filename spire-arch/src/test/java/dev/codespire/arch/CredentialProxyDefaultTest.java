package dev.codespire.arch;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every shipped default keeps each run's model credential in its model proxy (artyomsv/code-spire#662).
 *
 * <p>The mode is defaulted in three files, and a compose file's default wins over the worker's own. One left at an older
 * mode refuses every build on an API key in that stack, and no other test reads it. The chart's value is held by
 * {@code deploy/helm/spire/tests/render.sh}.
 *
 * <p>Comments are dropped before anything is read: a setting that is only described is not set.
 */
class CredentialProxyDefaultTest {

    private static final String WORKER = "spire-run-worker/src/main/resources/application.yml";

    private static final List<String> COMPOSE_FILES =
            List.of("deploy/compose.yml", "deploy/compose.ghcr.yml", "deploy/compose.worker.yml");

    /** The worker's own property. Its test profile holds the same keys two spaces deeper, and is not a default. */
    private static final Pattern WORKER_MODE = Pattern.compile("(?m)^ {4}credential-proxy:\\n {6}mode: (.+)$");

    @Test
    void everyShippedDefaultIsAll() {
        String worker = withoutComments(DockerSocketMountsAreOptInTest.read(file(WORKER)));
        assertEquals(List.of("${SPIRE_RUN_CREDENTIAL_PROXY_MODE:ALL}"), valuesOf(WORKER_MODE, worker), WORKER);

        for (String compose : COMPOSE_FILES) {
            assertEquals(List.of("${SPIRE_RUN_CREDENTIAL_PROXY_MODE:-ALL}"),
                    runWorkerVariable(compose, "SPIRE_RUN_CREDENTIAL_PROXY_MODE"), compose);
        }
    }

    /** With egress off no unit has a model proxy, so an operator's choice in .env must reach the worker. */
    @Test
    void everyComposeFileForwardsTheEgressMode() {
        for (String compose : COMPOSE_FILES) {
            assertEquals(List.of("${SPIRE_RUN_EGRESS_MODE:-report}"),
                    runWorkerVariable(compose, "SPIRE_RUN_EGRESS_MODE"), compose);
        }
    }

    /** Each value the run worker's service sets the variable to: exactly one when the file is right. */
    private static List<String> runWorkerVariable(String compose, String name) {
        String service = DockerSocketMountsAreOptInTest.servicesIn(file(compose)).getOrDefault("run-worker", "");
        return valuesOf(Pattern.compile("(?m)^ {6}" + name + ": (.+)$"), withoutComments(service));
    }

    private static List<String> valuesOf(Pattern setting, String text) {
        return setting.matcher(text).results().map((MatchResult match) -> match.group(1).strip()).toList();
    }

    private static String withoutComments(String yaml) {
        return yaml.lines().filter(line -> !line.strip().startsWith("#")).collect(Collectors.joining("\n"));
    }

    private static Path file(String relative) {
        return DockerSocketMountsAreOptInTest.repoRoot().resolve(relative);
    }
}
