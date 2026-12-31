package dev.codespire.runtime;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * What a unit's model proxy saw, read once after the agent has gone (harness reviews step 3).
 *
 * <p>{@code unauthorized} counts the 401 answers under the route the model proxy logged them by: a declared exact path,
 * or a declared prefix and {@code *}, never the agent's own path. The arm does not know which route is a model call;
 * the harness does, and only a 401 there is a refused credential ({@link #rejectedOn}). A 401 elsewhere (an account
 * check) or any 403 (a challenge, an entitlement answer) is not, and marking a pool member on one would retire a
 * healthy credential until an operator replaces it. {@code refusedPaths} are the distinct targets the model proxy
 * refused before contacting the vendor, as it logs them: a fixed token ({@code <refused>}), never the target the agent
 * sent, which may name a person or hold a value. {@code rateLimited} counts the 429 answers the same way, and
 * {@code lastLimits} is the last {@code spire-limit} line, or null. {@code requestIds} holds the last request id the
 * vendor gave on each route, oldest first.
 */
public record ModelProxyReport(int requests, Map<String, Integer> unauthorized, List<String> refusedPaths,
        Map<String, Integer> rateLimited, ModelLimits lastLimits, List<RequestId> requestIds,
        List<Outcome> outcomes) {

    public ModelProxyReport(int requests, Map<String, Integer> unauthorized, List<String> refusedPaths,
            Map<String, Integer> rateLimited, ModelLimits lastLimits, List<RequestId> requestIds) {
        this(requests, unauthorized, refusedPaths, rateLimited, lastLimits, requestIds, List.of());
    }

    /** The latest completion on a route. An empty digest supersedes any earlier error. */
    public record Outcome(String route, String digest) {
    }

    /** Only the last completed model call can corroborate the terminal error. */
    public String errorDigestOn(Set<String> modelCallPaths) {
        return outcomes.reversed().stream().filter(outcome -> modelCallPaths.contains(outcome.route()))
                .map(Outcome::digest).findFirst().orElse("");
    }

    /** The id the vendor gave an answer on {@code route}. */
    public record RequestId(String route, String id) {

        public RequestId {
            Objects.requireNonNull(route, "route");
            Objects.requireNonNull(id, "id");
        }
    }

    /** A report with no request id. */
    public ModelProxyReport(int requests, Map<String, Integer> unauthorized, List<String> refusedPaths,
            Map<String, Integer> rateLimited, ModelLimits lastLimits) {
        this(requests, unauthorized, refusedPaths, rateLimited, lastLimits, List.of());
    }

    /** A report with no 429 answers and no limit line. */
    public ModelProxyReport(int requests, Map<String, Integer> unauthorized, List<String> refusedPaths) {
        this(requests, unauthorized, refusedPaths, Map.of(), null);
    }

    /** A unit with no model proxy, or one whose log could not be read. */
    public static final ModelProxyReport NONE = new ModelProxyReport(0, Map.of(), List.of());

    public ModelProxyReport {
        unauthorized = Map.copyOf(Objects.requireNonNull(unauthorized, "unauthorized"));
        refusedPaths = List.copyOf(Objects.requireNonNull(refusedPaths, "refusedPaths"));
        rateLimited = Map.copyOf(Objects.requireNonNull(rateLimited, "rateLimited"));
        outcomes = List.copyOf(outcomes);
        requestIds = List.copyOf(Objects.requireNonNull(requestIds, "requestIds"));
        long answered = 0;
        for (int count : unauthorized.values()) {
            if (count < 1) {
                throw new IllegalArgumentException("a route is counted only with at least one 401, not " + count);
            }
            answered += count;
        }
        for (int count : rateLimited.values()) {
            if (count < 1) {
                throw new IllegalArgumentException("a route is counted only with at least one 429, not " + count);
            }
            answered += count;
        }
        if (requests < 0 || answered > requests) {
            throw new IllegalArgumentException("a model proxy report counts requests (" + requests
                    + ") and the 401 and 429 answers among them (" + answered + ")");
        }
    }

    /** The last request id the vendor gave on {@code modelCallPaths}: what its support asks for. */
    public Optional<String> lastRequestOn(Set<String> modelCallPaths) {
        return requestIds.reversed().stream()
                .filter(request -> modelCallPaths.contains(request.route()))
                .map(RequestId::id)
                .findFirst();
    }

    /** How many 401 answers came on {@code modelCallPaths}: the calls whose 401 is the vendor refusing the credential. */
    public int rejectedOn(Set<String> modelCallPaths) {
        int rejected = 0;
        for (Map.Entry<String, Integer> route : unauthorized.entrySet()) {
            if (modelCallPaths.contains(route.getKey())) {
                rejected += route.getValue();
            }
        }
        return rejected;
    }

    /** How many 429 answers came on {@code modelCallPaths}: the calls whose 429 is the vendor limiting the account. */
    public int rateLimitedOn(Set<String> modelCallPaths) {
        int limited = 0;
        for (Map.Entry<String, Integer> route : rateLimited.entrySet()) {
            if (modelCallPaths.contains(route.getKey())) {
                limited += route.getValue();
            }
        }
        return limited;
    }
}
