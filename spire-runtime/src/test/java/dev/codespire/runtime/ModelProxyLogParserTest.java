package dev.codespire.runtime;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The model proxy's report lines, {@code spire-model <METHOD> <route> -> <status|refused|aborted>}, read back. The
 * parser knows no harness: every 401 is counted under the route the proxy logged, whatever that route is.
 */
class ModelProxyLogParserTest {

    @Test
    void onlyTheFinalBadRequestCanConfirmAnError() {
        String digest = "a".repeat(64);
        String line = "spire-model POST /TEST/model -> 400 error=" + digest;
        Set<String> routes = Set.of("/TEST/model");
        assertEquals(digest, ModelProxyLogParser.parse(List.of(line)).errorDigestOn(routes));
        assertEquals("", ModelProxyLogParser.parse(List.of(line.replace("400", "200"))).errorDigestOn(routes));
        assertEquals("", ModelProxyLogParser.parse(List.of(line, "spire-model POST /TEST/model -> 400"))
                .errorDigestOn(routes));
    }

    @Test
    void theLastModelCompletionWinsAcrossRoutesAndAccountChecks() {
        String digest = "b".repeat(64);
        String failure = "spire-model POST /TEST/model -> 400 error=" + digest;
        String success = "spire-model POST /TEST/other -> 200";
        String account = "spire-model GET /TEST/account -> 200";
        Set<String> routes = Set.of("/TEST/model", "/TEST/other");

        ModelProxyReport report = ModelProxyLogParser.parse(List.of(failure, success, account));
        assertEquals("", report.errorDigestOn(routes));
        assertEquals(digest, report.errorDigestOn(Set.of("/TEST/model")));
        assertEquals(digest, ModelProxyLogParser.parse(List.of(failure, success, failure, account))
                .errorDigestOn(routes));
        assertEquals("", ModelProxyLogParser.parse(List.of(failure, "spire-model POST /TEST/model -> 200"))
                .errorDigestOn(routes));
    }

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

    @Test
    void theLastRequestIdOfAModelCallIsKept() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-request /TEST/model 200 id=TEST-req_1",
                "spire-model POST /TEST/model -> 200",
                "spire-request /TEST/other-model 200 id=TEST-req_2",
                "spire-request /TEST/model 400 id=TEST-req_3",
                "spire-request /TEST/account/check 200 id=TEST-req_4"));

        assertEquals(Optional.of("TEST-req_3"),
                report.lastRequestOn(Set.of("/TEST/model", "/TEST/other-model")), "the last in the log, not by route");
        assertEquals(Optional.empty(), report.lastRequestOn(Set.of("/TEST/none")));
        assertEquals(1, report.requests(), "an id line is not a request");
    }

    @Test
    void requestIdsAreKeptForABoundedNumberOfRoutesAndAKeptRouteStillMoves() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < ModelProxyLogParser.MAX_ROUTES + 50; i++) {
            lines.add("spire-request /TEST/r" + i + " 200 id=TEST-req_" + i);
        }
        lines.add("spire-request /TEST/r0 200 id=TEST-newer");

        ModelProxyReport report = ModelProxyLogParser.parse(lines);

        assertEquals(ModelProxyLogParser.MAX_ROUTES, report.requestIds().size());
        assertEquals(Optional.of("TEST-newer"), report.lastRequestOn(Set.of("/TEST/r0")));
        assertEquals(Optional.empty(), report.lastRequestOn(Set.of("/TEST/r" + ModelProxyLogParser.MAX_ROUTES)));
    }

    @Test
    void aRequestIdLineThatDoesNotFitIsIgnored() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-request /TEST/model 200 id=TEST two", "spire-request /TEST/model 200 id="));

        assertEquals(List.of(), report.requestIds());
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
    void countsLimitedAnswersByRouteFromTheirLimitLines() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-limit /TEST/model 429 at=1",
                "spire-model POST /TEST/model -> 429",
                "spire-limit /TEST/model 429 at=2",
                "spire-model POST /TEST/model -> 429",
                "spire-limit /TEST/model 429 at=3",
                "spire-model POST /TEST/model -> 429",
                "spire-limit /TEST/other 429 at=4",
                "spire-model POST /TEST/other -> 429"));

        assertEquals(Map.of("/TEST/model", 3, "/TEST/other", 1), report.rateLimited());
        assertEquals(4, report.requests());
    }

    /** The limit line is written at header time; a body that never arrives ends the request as aborted, not 429. */
    @Test
    void aLimitedAnswerWhoseBodyWasAbortedIsStillCounted() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-limit /TEST/model 429 at=1 retry-after=60",
                "spire-model POST /TEST/model -> aborted"));

        assertEquals(1, report.requests());
        assertEquals(Map.of("/TEST/model", 1), report.rateLimited());
    }

    @Test
    void aRequestLineWithA429AloneIsNotCounted() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of("spire-model POST /TEST/model -> 429"));

        assertEquals(1, report.requests());
        assertEquals(Map.of(), report.rateLimited());
    }

    @Test
    void aLimitLineWithNoRequestLineIsClampedToTheRequests() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-model POST /TEST/model -> 401",
                "spire-limit /TEST/model 429 at=1",
                "spire-limit /TEST/model 429 at=2"));

        assertEquals(1, report.requests());
        assertEquals(Map.of("/TEST/model", 1), report.unauthorized());
        assertEquals(Map.of(), report.rateLimited());
    }

    @Test
    void theLastLineReadIsTheLastSuccessAfterALimit() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-limit /TEST/model 200 at=1000 x-codex-primary-used-percent=40",
                "spire-model POST /TEST/model -> 200",
                "spire-limit /TEST/model 429 at=2000 retry-after=60",
                "spire-model POST /TEST/model -> 429",
                "spire-limit /TEST/model 200 at=3000 x-codex-primary-used-percent=40",
                "spire-model POST /TEST/model -> 200"));

        assertEquals(new ModelLimits(Instant.ofEpochSecond(3000), Map.of("x-codex-primary-used-percent", 40.0)),
                report.lastLimits());
        assertEquals(Map.of("/TEST/model", 1), report.rateLimited());
        assertEquals(3, report.requests());
    }

    @Test
    void keepsTheLastLimitLine() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-limit /TEST/model 200 at=1000 x-codex-primary-used-percent=40.5",
                "spire-limit /TEST/model 429 at=2000 x-codex-primary-used-percent=100"));

        assertEquals(new ModelLimits(Instant.ofEpochSecond(2000), Map.of("x-codex-primary-used-percent", 100.0)),
                report.lastLimits());
    }

    @Test
    void ignoresALimitLineThatDoesNotMatchWhole() {
        StringBuilder many = new StringBuilder("spire-limit /TEST/model 429 at=1");
        for (int i = 0; i < 17; i++) {
            many.append(" n").append(i).append("=1");
        }
        String longRoute = "spire-limit /" + "a".repeat(256) + " 429 at=1 x=1";

        for (String line : List.of(
                "spire-limit /TEST/model 429 at=1 x=1 trailing",
                many.toString(),
                "spire-limit /TEST/model 429 at=1 x=1e5",
                "spire-limit /TEST/model 429 at=1 X-Codex=1",
                longRoute)) {
            assertNull(ModelProxyLogParser.parse(List.of(line)).lastLimits(), line);
        }
    }

    @Test
    void aRejectedLimitLineKeepsTheEarlierOne() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-limit /TEST/model 200 at=1000 x=1",
                "spire-limit /TEST/model 429 at=2000 x=1 x=2"));

        assertEquals(new ModelLimits(Instant.ofEpochSecond(1000), Map.of("x", 1.0)), report.lastLimits());
    }

    /** The longest line the pattern allows is far under MAX_LINE_CHARS, so that bound never decides a limit line. */
    @Test
    void theLongestValidLimitLineIsRead() {
        StringBuilder line = new StringBuilder("spire-limit /" + "a".repeat(255) + " 429 at=999999999999");
        for (int i = 0; i < 16; i++) {
            line.append(' ').append("n".repeat(62)).append(String.format("%02d", i)).append("=999999999999.9999");
        }

        assertEquals(16, ModelProxyLogParser.parse(List.of(line.toString())).lastLimits().numbers().size());
    }

    @Test
    void aLimitLineIsNotARequest() {
        ModelProxyReport report = ModelProxyLogParser.parse(List.of(
                "spire-model POST /TEST/model -> 429",
                "spire-limit /TEST/model 429 at=1 x=1"));

        assertEquals(1, report.requests());
    }

    @Test
    void anOverlongLineIsIgnored() {
        String path = "/TEST/" + "a".repeat(ModelProxyLogParser.MAX_LINE_CHARS);

        assertEquals(ModelProxyReport.NONE, ModelProxyLogParser.parse(List.of("spire-model GET " + path + " -> refused")));
    }
}
