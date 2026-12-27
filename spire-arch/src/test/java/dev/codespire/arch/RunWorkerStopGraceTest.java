package dev.codespire.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The run worker gets 90 s to stop in both packaged stacks, more than its shutdown budget (artyomsv/code-spire#555).
 *
 * <p>Docker's default stop grace is 10 s. A worker killed inside it leaves its open review runs unreported, so each
 * waits for the next worker's watchdog. The chart's 90 s is held by {@code deploy/helm/spire/tests/render.sh}.
 */
class RunWorkerStopGraceTest {

    private static final List<String> COMPOSE_FILES =
            List.of("deploy/compose.yml", "deploy/compose.ghcr.yml", "deploy/compose.worker.yml");

    private static final String STOP_GRACE = "stop_grace_period: 90s";

    private static final Duration GRACE = Duration.ofSeconds(90);

    private static final String WORKER_CONFIG = "spire-run-worker/src/main/resources/application.yml";

    private static final Pattern BUDGET_DEFAULT = Pattern.compile("shutdown-budget: \\$\\{SPIRE_RUN_SHUTDOWN_BUDGET:(\\d+)s}");

    @Test
    void theRunWorkerHasNinetySecondsToStopInEachFile() {
        for (String file : COMPOSE_FILES) {
            Map<String, String> services =
                    DockerSocketMountsAreOptInTest.servicesIn(DockerSocketMountsAreOptInTest.repoRoot().resolve(file));
            String worker = services.getOrDefault("run-worker", "");
            assertTrue(worker.contains(STOP_GRACE), file + ": the run worker needs " + STOP_GRACE
                    + "; Docker kills it after 10 s, in the middle of its reports");
        }
    }

    @Test
    void theShutdownBudgetEndsBeforeTheGrace() {
        String config = DockerSocketMountsAreOptInTest.read(DockerSocketMountsAreOptInTest.repoRoot().resolve(WORKER_CONFIG));
        Matcher budget = BUDGET_DEFAULT.matcher(config);

        assertTrue(budget.find(), WORKER_CONFIG + " declares no spire.run.shutdown-budget in whole seconds");
        Duration declared = Duration.ofSeconds(Long.parseLong(budget.group(1)));
        assertTrue(declared.compareTo(GRACE) < 0, "a budget of " + declared + " outlives the " + GRACE + " stop grace");
    }
}
