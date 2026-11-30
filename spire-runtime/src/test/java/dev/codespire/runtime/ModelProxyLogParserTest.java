package dev.codespire.runtime;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The model proxy's report lines, {@code spire-model <METHOD> <route> -> <status|refused|aborted>}, read back. The
 * parser knows no harness: every 401 is counted under the route the proxy logged, whatever that route is.
 */
class ModelProxyLogParserTest {

    @Test
    void aFourOhOneIsCountedUnderItsOwnRouteWhateverTheRoute() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-model POST /TEST/model -> 401",
                "spire-model POST /TEST/model -> 401",
                "spire-model GET /TEST/account/check -> 401",
                "spire-model GET /TEST/prefix/* -> 401"));

        assertEquals(new ModelProxyReport(4, Map.of("/TEST/model", 2, "/TEST/account/check", 1, "/TEST/prefix/*", 1),
                List.of()), report);
    }

    /** A 403 can be a challenge or an entitlement answer: it is a request and nothing more. */
    @Test
    void aFourOhThreeIsNotCounted() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-model POST /TEST/model -> 403",
                "spire-model POST /TEST/model -> 200"));

        assertEquals(new ModelProxyReport(2, Map.of(), List.of()), report);
    }

    @Test
    void atMostTwoHundredFiftySixDistinctRoutesAreKept() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < ModelProxyLogParser.MAX_ROUTES + 50; i++) {
            lines.add("spire-model GET /TEST/r" + i + " -> 401");
        }
        lines.add("spire-model GET /TEST/r0 -> 401");

        ModelProxyReport report = ModelProxyLogParser.parse(lines);

        assertEquals(256, ModelProxyLogParser.MAX_ROUTES);
        assertEquals(ModelProxyLogParser.MAX_ROUTES, report.unauthorized().size());
        assertEquals(2, report.unauthorized().get("/TEST/r0"), "a route already kept keeps counting");
        assertFalse(report.unauthorized().containsKey("/TEST/r" + ModelProxyLogParser.MAX_ROUTES));
        assertEquals(ModelProxyLogParser.MAX_ROUTES + 51, report.requests(), "every request is still counted");
    }

    /** A refused request is logged as a fixed token, never its target; the report keeps that token once. */
    @Test
    void aRefusedRequestIsReportedByItsToken() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-model GET <refused> -> refused",
                "spire-model DELETE <refused> -> refused"));

        assertEquals(new ModelProxyReport(2, Map.of(), List.of("<refused>")), report);
    }

    @Test
    void aRefusedPathIsRecordedOnce() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-model GET /TEST/files -> refused",
                "spire-model GET /TEST/files -> refused",
                "spire-model GET /TEST/models -> refused",
                "spire-model POST /TEST/model -> aborted"));

        assertEquals(new ModelProxyReport(4, Map.of(), List.of("/TEST/files", "/TEST/models")), report);
    }

    @Test
    void otherLinesAreIgnored() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-model: SPIRE_MODEL_SECRET is required",
                "Exception in thread main",
                "spire-model POST /TEST/model -> maybe",
                "spire-model POST /TEST/model ->  401",
                "xspire-model POST /TEST/model -> 401",
                "spire-model POST /TEST/model -> 401 trailing"));

        assertEquals(ModelProxyReport.NONE, report);
    }

    @Test
    void theRefusedPathsAreBounded() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < ModelProxyLogParser.MAX_REFUSED_PATHS + 50; i++) {
            lines.add("spire-model GET /TEST/p" + i + " -> refused");
        }

        ModelProxyReport report = ModelProxyLogParser.parse(lines);

        assertEquals(ModelProxyLogParser.MAX_REFUSED_PATHS, report.refusedPaths().size());
        assertEquals("/TEST/p0", report.refusedPaths().getFirst());
        assertEquals(256, ModelProxyLogParser.MAX_REFUSED_PATHS);
    }

    @Test
    void theLogIsReadOnlyToItsCharacterBound() {
        assertEquals(8 * 1024 * 1024, ModelProxyLogParser.MAX_LOG_CHARS);
        String line = "spire-model POST /TEST/model -> 401";
        List<String> lines = new ArrayList<>();
        int fitting = ModelProxyLogParser.MAX_LOG_CHARS / (line.length() + 1);
        for (int i = 0; i < fitting + 100; i++) {
            lines.add(line);
        }

        ModelProxyReport report = ModelProxyLogParser.parse(lines);

        assertEquals(fitting, report.requests(), "lines past the bound are not read");
        assertEquals(Map.of("/TEST/model", fitting), report.unauthorized());
    }

    @Test
    void anOverlongLineIsIgnored() {
        String path = "/TEST/" + "a".repeat(ModelProxyLogParser.MAX_LINE_CHARS);

        assertEquals(ModelProxyReport.NONE, ModelProxyLogParser.parse(List.of("spire-model GET " + path + " -> refused")));
    }
}
