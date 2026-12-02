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
 * report is that token. Every 401 is counted under its route; which routes are model calls is the harness's knowledge,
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

    private static final Pattern LINE = Pattern.compile("^spire-model (\\S{1,256}) (\\S{1,256}) -> (\\d{3}|refused|aborted)$");

    private static final Pattern LIMIT = Pattern.compile(
            "^spire-limit (\\S{1,256}) (\\d{3}) at=(\\d{1,12})"
                    + "((?: [a-z0-9-]{1,64}=\\d{1,12}(?:\\.\\d{1,4})?){0,16})$");

    private static final String RATE_LIMITED = "429";

    private static final String UNAUTHORIZED = "401";

    private static final String REFUSED = "refused";

    private ModelProxyLogParser() {
    }

    public static ModelProxyReport parse(List<String> lines) {
        int requests = 0;
        Map<String, Integer> unauthorized = new LinkedHashMap<>();
        Map<String, Integer> rateLimited = new LinkedHashMap<>();
        ModelLimits lastLimits = null;
        Set<String> refused = new LinkedHashSet<>();
        long read = 0;
        for (String line : lines) {
            read += line.length() + 1L;
            if (read > MAX_LOG_CHARS) break;
            if (line.length() > MAX_LINE_CHARS) continue;
            Matcher limit = LIMIT.matcher(line);
            if (limit.matches()) {
                ModelLimits parsed = limits(limit);
                if (parsed != null) {
                    lastLimits = parsed;
                }
                continue;
            }
            Matcher request = LINE.matcher(line);
            if (!request.matches()) continue;
            requests++;
            String route = request.group(2);
            String outcome = request.group(3);
            if (UNAUTHORIZED.equals(outcome)) {
                count(unauthorized, route);
            } else if (RATE_LIMITED.equals(outcome)) {
                count(rateLimited, route);
            } else if (REFUSED.equals(outcome) && refused.size() < MAX_REFUSED_PATHS) {
                refused.add(route);
            }
        }
        return new ModelProxyReport(requests, unauthorized, List.copyOf(refused), rateLimited, lastLimits);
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
