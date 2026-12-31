package dev.codespire.runtime;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The model proxy's log, read back as a {@link ModelProxyReport}. Shared by every arm, so each reads the same lines the
 * same way.
 *
 * <p>The proxy writes one line per request, {@code spire-model <METHOD> <route> -> <status|refused|aborted>}
 * (spire-model-proxy's {@code RequestLine}). The route is never the agent's path: it is an exact path the route
 * declares, a declared prefix and {@code *}, or {@code <refused>} for every refused request, so a refused "path" in the
 * report is that token. Every 401 is counted under its route, and every 429 from its {@code spire-limit} line (written for each 429 at header time, so a body that never arrives still counts); which routes are model calls is the harness's knowledge,
 * not the arm's, and the run worker asks the report about those ({@link ModelProxyReport#rejectedOn}). The method stays
 * the agent's, reduced to visible ASCII and 16 characters, so the line is matched whole and strictly, anything else in
 * the log (the proxy's own startup refusal, a JVM message) is ignored, and what reading the log costs is bounded like
 * the egress proxy's ({@link ProxyLogParser}): {@link #MAX_LOG_CHARS} in all, {@link #MAX_LINE_CHARS} a line,
 * {@link #MAX_ROUTES} distinct routes with a 401 and {@link #MAX_REFUSED_PATHS} distinct refused paths.
 */
public final class ModelProxyLogParser {

    public static final int MAX_LOG_CHARS = ProxyLogParser.MAX_LOG_CHARS;

    public static final int MAX_ROUTES = 256;

    static final int MAX_LINE_CHARS = ProxyLogParser.MAX_LINE_CHARS;

    static final int MAX_REFUSED_PATHS = 256;

    private static final Pattern LINE = Pattern.compile("^spire-model (\\S{1,256}) (\\S{1,256}) -> (\\d{3}|refused|aborted)(?: error=([0-9a-f]{64}))?$");

    private static final Pattern LIMIT = Pattern.compile(
            "^spire-limit (\\S{1,256}) (\\d{3}) at=(\\d{1,12})"
                    + "((?: [a-z0-9-]{1,64}=\\d{1,12}(?:\\.\\d{1,4})?){0,16})$");

    private static final Pattern REQUEST_ID =
            Pattern.compile("^spire-request (\\S{1,256}) \\d{3} id=([A-Za-z0-9_-]{1,128})$");

    private static final String RATE_LIMITED = "429";

    private static final String UNAUTHORIZED = "401";

    private static final String REFUSED = "refused";

    private ModelProxyLogParser() {
    }

    public static ModelProxyReport parse(List<String> lines) {
        return parse(lines, true);
    }

    public static ModelProxyReport parse(ProxyLog log) {
        return parse(log.lines(), log.complete());
    }

    private static ModelProxyReport parse(List<String> lines, boolean complete) {
        Tally tally = new Tally();
        long read = 0;
        for (String line : lines) {
            read += line.length() + 1L;
            if (read > MAX_LOG_CHARS) {
                return tally.report(false);
            }
            if (line.length() <= MAX_LINE_CHARS) {
                tally.add(line);
            }
        }
        return tally.report(complete);
    }

    /** What the lines read so far add up to. */
    private static final class Tally {
        private int requests;
        private final Map<String, Integer> unauthorized = new LinkedHashMap<>();
        private final Map<String, Integer> limited = new LinkedHashMap<>();
        private final Set<String> refused = new LinkedHashSet<>();
        private final Map<String, String> requestIds = new LinkedHashMap<>();
        private ModelLimits lastLimits;
        private final LinkedHashMap<String, String> outcomes = new LinkedHashMap<>();

        void add(String line) {
            Matcher limit = LIMIT.matcher(line);
            if (limit.matches()) {
                addLimit(limit);
                return;
            }
            Matcher requestId = REQUEST_ID.matcher(line);
            if (requestId.matches()) {
                addRequestId(requestId.group(1), requestId.group(2));
                return;
            }
            Matcher request = LINE.matcher(line);
            if (request.matches()) {
                String digest = request.group(3).equals("400") && request.group(4) != null ? request.group(4) : "";
                outcomes.putLast(request.group(2), digest);
                if (outcomes.size() > MAX_ROUTES) {
                    outcomes.pollFirstEntry();
                }
                addRequest(request.group(2), request.group(3));
            }
        }

        /** A 429 is counted here, not on its request line: this line is written for every 429, before the body. */
        private void addLimit(Matcher limit) {
            if (RATE_LIMITED.equals(limit.group(2))) {
                count(limited, limit.group(1));
            }
            ModelLimits parsed = limits(limit);
            if (parsed != null) {
                lastLimits = parsed;
            }
        }

        /** Only the last id of a route is kept, moved to the end so the order is the log's. */
        private void addRequestId(String route, String id) {
            boolean known = requestIds.remove(route) != null;
            if (known || requestIds.size() < MAX_ROUTES) {
                requestIds.put(route, id);
            }
        }

        private void addRequest(String route, String outcome) {
            requests++;
            if (UNAUTHORIZED.equals(outcome)) {
                count(unauthorized, route);
            } else if (REFUSED.equals(outcome) && refused.size() < MAX_REFUSED_PATHS) {
                refused.add(route);
            }
        }

        ModelProxyReport report(boolean complete) {
            // Without a candidate digest the completion order cannot affect any lookup.
            List<ModelProxyReport.Outcome> evidence = !complete || outcomes.values().stream().allMatch(String::isEmpty)
                    ? List.of() : outcomes.entrySet().stream()
                            .map(entry -> new ModelProxyReport.Outcome(entry.getKey(), entry.getValue())).toList();
            return new ModelProxyReport(requests, unauthorized, List.copyOf(refused), clamped(), lastLimits,
                    requestIds.entrySet().stream()
                            .map(entry -> new ModelProxyReport.RequestId(entry.getKey(), entry.getValue())).toList(), evidence);
        }

        /**
         * The 429s that fit: a limit line whose request line is missing (a log cut at the bound) must not make the
         * answers outnumber the requests, so counts are kept in log order while 401s and 429s together stay within
         * {@code requests}.
         */
        private Map<String, Integer> clamped() {
            int room = requests - unauthorized.values().stream().mapToInt(Integer::intValue).sum();
            Map<String, Integer> kept = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> route : limited.entrySet()) {
                int take = Math.min(route.getValue(), Math.max(room, 0));
                if (take > 0) {
                    kept.put(route.getKey(), take);
                    room -= take;
                }
            }
            return kept;
        }
    }

    /** A route already counted keeps counting; a new one is kept while fewer than {@link #MAX_ROUTES} are. */
    private static void count(Map<String, Integer> counts, String route) {
        if (counts.size() < MAX_ROUTES || counts.containsKey(route)) {
            counts.merge(route, 1, Integer::sum);
        }
    }

    /** The numbers of a matched limit line; null when a name repeats (the proxy never writes one). */
    private static ModelLimits limits(Matcher limit) {
        Map<String, Double> numbers = new LinkedHashMap<>();
        for (String pair : limit.group(4).trim().split(" ")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            if (numbers.put(pair.substring(0, eq), Double.valueOf(pair.substring(eq + 1))) != null) {
                return null;
            }
        }
        return new ModelLimits(Instant.ofEpochSecond(Long.parseLong(limit.group(3))), numbers);
    }
}
