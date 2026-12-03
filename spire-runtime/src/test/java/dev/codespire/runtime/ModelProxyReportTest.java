package dev.codespire.runtime;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The model proxy's report: 401 answers by route, and the count on the routes a harness names as its model calls. */
class ModelProxyReportTest {

    @Test
    void rejectedOnCountsOnlyTheNamedRoutes() {
        ModelProxyReport report = new ModelProxyReport(5, Map.of("/TEST/model", 2, "/TEST/account", 1), List.of());

        assertEquals(2, report.rejectedOn(Set.of("/TEST/model")));
        assertEquals(3, report.rejectedOn(Set.of("/TEST/model", "/TEST/account")));
        assertEquals(0, report.rejectedOn(Set.of("/TEST/elsewhere")));
        assertEquals(0, report.rejectedOn(Set.of()));
    }

    @Test
    void moreUnauthorizedThanRequestsIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new ModelProxyReport(2, Map.of("/TEST/model", 2, "/TEST/account", 1), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ModelProxyReport(1, Map.of("/TEST/model", 0), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ModelProxyReport(-1, Map.of(), List.of()));
    }

    @Test
    void theMapIsCopied() {
        Map<String, Integer> unauthorized = new HashMap<>(Map.of("/TEST/model", 1));
        ModelProxyReport report = new ModelProxyReport(3, unauthorized, List.of());

        unauthorized.put("/TEST/model", 3);

        assertEquals(Map.of("/TEST/model", 1), report.unauthorized());
        assertThrows(UnsupportedOperationException.class, () -> report.unauthorized().put("/TEST/other", 1));
    }

    @Test
    void rateLimitedOnCountsOnlyModelCallPaths() {
        ModelProxyReport report = new ModelProxyReport(6, Map.of("/TEST/account", 1), List.of(),
                Map.of("/TEST/model", 3, "/TEST/other", 1), null);

        assertEquals(3, report.rateLimitedOn(Set.of("/TEST/model")));
        assertEquals(4, report.rateLimitedOn(Set.of("/TEST/model", "/TEST/other")));
        assertEquals(0, report.rateLimitedOn(Set.of()));
    }

    @Test
    void limitedAnswersCountAmongTheRequestsWithTheUnauthorized() {
        assertThrows(IllegalArgumentException.class,
                () -> new ModelProxyReport(3, Map.of("/TEST/model", 2), List.of(), Map.of("/TEST/model", 2), null));
        assertThrows(IllegalArgumentException.class,
                () -> new ModelProxyReport(3, Map.of(), List.of(), Map.of("/TEST/model", 0), null));
    }

    @Test
    void noneIsEmpty() {
        assertEquals(new ModelProxyReport(0, Map.of(), List.of()), ModelProxyReport.NONE);
    }
}
