package dev.codespire.arch;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every shipped default keeps each run's model credential in its model proxy (artyomsv/code-spire#662).
 *
 * <p>The mode is defaulted in three files, and a compose file's default wins over the worker's own. One left at an older
 * mode refuses every build on an API key in that stack, and no other test reads it. The chart's value is held by
 * {@code deploy/helm/spire/tests/render.sh}.
 */
class CredentialProxyDefaultTest {

    /** The default in {@code ${NAME:default}} (the worker) and {@code ${NAME:-default}} (compose). */
    private static final Pattern DEFAULT = Pattern.compile("\\$\\{SPIRE_RUN_CREDENTIAL_PROXY_MODE:-?([^}]*)}");

    private static final List<String> FILES = List.of("spire-run-worker/src/main/resources/application.yml",
            "deploy/compose.yml", "deploy/compose.ghcr.yml");

    /** One default per file, so a file that lost its line, or was read empty, fails instead of passing. */
    @Test
    void everyShippedDefaultIsAll() {
        for (String file : FILES) {
            String text = DockerSocketMountsAreOptInTest.read(DockerSocketMountsAreOptInTest.repoRoot().resolve(file));
            List<String> defaults = DEFAULT.matcher(text).results().map(match -> match.group(1)).toList();

            assertEquals(List.of("ALL"), defaults, file + ": the default of SPIRE_RUN_CREDENTIAL_PROXY_MODE");
        }
    }
}
