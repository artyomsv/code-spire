package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.runtime.ModelProxyReport;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The model proxy's report decides the cause of a failed run: a refused credential, then a limit, then a refused path. */
class ModelProxyResultsTest {

    private static final String MODEL = "/TEST/model";

    private static final Set<String> PATHS = Set.of(MODEL);

    @Test
    void aLimitOnTheModelCallPathIsRateLimited() {
        ModelProxyReport report = new ModelProxyReport(2, Map.of(), List.of(), Map.of(MODEL, 2), null);

        ModelProxyResults.Explained explained = ModelProxyResults.explain(report, PATHS, "TEST exit 1").orElseThrow();

        assertEquals(RunFailureCause.CREDENTIAL_RATE_LIMITED, explained.cause());
        assertTrue(explained.detail().contains("2 model call(s) answered 429"), explained.detail());
    }

    @Test
    void aLimitOffTheModelCallPathExplainsNothing() {
        ModelProxyReport report = new ModelProxyReport(1, Map.of(), List.of(), Map.of("/TEST/other", 1), null);

        assertEquals(Optional.empty(), ModelProxyResults.explain(report, PATHS, "TEST exit 1"));
    }

    @Test
    void aRefusedCredentialIsNamedBeforeALimit() {
        ModelProxyReport report = new ModelProxyReport(2, Map.of(MODEL, 1), List.of(), Map.of(MODEL, 1), null);

        assertEquals(RunFailureCause.CREDENTIAL_REJECTED,
                ModelProxyResults.explain(report, PATHS, "TEST exit 1").orElseThrow().cause());
    }

    @Test
    void aLimitIsNamedBeforeARefusedPath() {
        ModelProxyReport report = new ModelProxyReport(2, Map.of(), List.of("<refused>"), Map.of(MODEL, 1), null);

        assertEquals(RunFailureCause.CREDENTIAL_RATE_LIMITED,
                ModelProxyResults.explain(report, PATHS, "TEST exit 1").orElseThrow().cause());
    }
}
