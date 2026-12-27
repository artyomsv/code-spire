package dev.codespire.scm.github;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.http.usage.ForgeApiMeter;
import dev.codespire.http.usage.ForgeApiRequest;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * Thin HTTP layer over the GitHub REST API (api.github.com). As in the Bitbucket
 * adapter, redirects are followed MANUALLY with host pinning — the bot's
 * Authorization header is only ever sent to the configured API host, never to a
 * cross-host redirect target (security review finding L1). The token is never
 * logged. The PR diff is requested with the {@code application/vnd.github.diff}
 * media type, which returns raw unified-diff text (SCM-MAPPING §3).
 */
public class GitHubClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_REDIRECTS = 3;
    private static final String JSON_MEDIA = "application/vnd.github+json";
    private static final String DIFF_MEDIA = "application/vnd.github.diff";
    /** File contents as bytes rather than the base64-in-JSON envelope the default media type returns. */
    private static final String RAW_MEDIA = "application/vnd.github.raw";
    private static final String API_VERSION = "2022-11-28";

    private final HttpClient http;
    private final ObjectMapper mapper;
    final URI baseUri;
    private final String authorization;
    private final ForgeApiMeter meter;
    private final Duration limit;

    public GitHubClient(GitHubConfig config, ObjectMapper mapper) {
        this(config, mapper, ForgeApiMeter.NONE);
    }

    /** A client whose every API request is reported to {@code meter}, under the account the token belongs to. */
    public GitHubClient(GitHubConfig config, ObjectMapper mapper, ForgeApiMeter meter) {
        this.meter = meter == null ? ForgeApiMeter.NONE : meter;
        this.http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER) // manual, host-pinned
                .connectTimeout(TIMEOUT)
                .build();
        this.mapper = mapper;
        this.baseUri = URI.create(config.baseUrl().replaceAll("/$", ""));
        this.authorization = "Bearer " + config.apiToken();
        this.limit = TIMEOUT;
    }

    private GitHubClient(GitHubClient from, Duration limit) {
        this.http = from.http;
        this.mapper = from.mapper;
        this.baseUri = from.baseUri;
        this.authorization = from.authorization;
        this.meter = from.meter;
        this.limit = limit;
    }

    /** This client with another time limit for each request; everything else, the refused redirects included, is shared. */
    GitHubClient withRequestLimit(Duration requestLimit) {
        return new GitHubClient(this, requestLimit);
    }

    public JsonNode getJson(String path) {
        return parse(send("GET", path, JSON_MEDIA, null));
    }

    /**
     * {@link #getIdentityJson} that ends within {@code left}, its redirects and body included. It establishes what the
     * forge holds, so another host may not answer it (artyomsv/code-spire#727).
     */
    JsonNode getJsonWithin(String path, Duration left) {
        GitHubClient bounded = left.compareTo(limit) < 0 ? withRequestLimit(left) : this;
        return TimedCall.within(left, "GET " + path, () -> bounded.getIdentityJson(path));
    }

    /** Identity and permission evidence may never be supplied by a redirected foreign origin. */
    public JsonNode getIdentityJson(String path) {
        return parse(send("GET", path, URI.create(baseUri + path), JSON_MEDIA, null, true));
    }

    /** The API host, so callers can key per-instance operational state (see {@code DiffSource.apiHost}). */
    public String apiHost() {
        return baseUri.getHost() != null ? baseUri.getHost() : baseUri.toString();
    }

    /** The PR's unified diff (vnd.github.diff media type). */
    public String getDiff(String path) {
        return send("GET", path, DIFF_MEDIA, null);
    }

    /** A file's contents verbatim (vnd.github.raw), rather than base64 inside a JSON envelope. */
    public String getRaw(String path) {
        return send("GET", path, RAW_MEDIA, null);
    }

    /**
     * The last {@code maxBytes} of a body that may be very large (a CI job's log), read as a stream (review quality
     * increment 6a). It follows the same host-pinned redirects as every GET: the token goes to the API host only,
     * never to the storage host a log redirects to. At most {@link BodyTail#MAX_READ_BYTES} are read, within
     * {@link BodyTail#DEADLINE} for the whole read; a longer body gives the tail of what was read, marked as not the end.
     * A non-2xx answer throws {@link GitHubApiException} with its status; a read past the deadline throws one with
     * status 408.
     */
    public LogTail getTail(String path, int maxBytes) {
        return getTail(path, maxBytes, BodyTail.DEADLINE);
    }

    /** {@link #getTail(String, int)} with another deadline, for tests. */
    LogTail getTail(String path, int maxBytes, Duration deadline) {
        long end = System.nanoTime() + deadline.toNanos();
        URI target = URI.create(baseUri + path);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpResponse<InputStream> response = execute("GET", path, target, JSON_MEDIA, null,
                    HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            if (status / 100 == 3) {
                BodyTail.closeQuietly(response.body());
                String location = response.headers().firstValue("Location")
                        .orElseThrow(() -> new GitHubApiException(status, "GET", path));
                target = redirectTarget(target, location, status, "GET", path);
                requireSafeRedirectTarget(target, status, "GET", path);
                continue;
            }
            if (status / 100 != 2) {
                BodyTail.closeQuietly(response.body());
                throw new GitHubApiException(status, "GET", path);
            }
            return BodyTail.read(response, new BodyTail.Ask(maxBytes, end, path));
        }
        throw new GitHubApiException(310, "GET", path); // too many redirects
    }

    public JsonNode postJson(String path, Object body) {
        try {
            return parse(send("POST", path, JSON_MEDIA, mapper.writeValueAsString(body)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public JsonNode patchJson(String path, Object body) {
        try {
            return parse(send("PATCH", path, JSON_MEDIA, mapper.writeValueAsString(body)));
        } catch (JsonProcessingException e) {
            throw new GitHubApiException(0, "PATCH", path, "request serialization failed: " + e.getMessage());
        }
    }

    public JsonNode putJson(String path, Object body) {
        try {
            return parse(send("PUT", path, JSON_MEDIA, mapper.writeValueAsString(body)));
        } catch (JsonProcessingException e) {
            throw new GitHubApiException(0, "PUT", path, "request serialization failed: " + e.getMessage());
        }
    }

    /**
     * A DELETE answering its 2xx status, so a caller can tell 204 from any other success. Any non-2xx
     * (a redirect included: a DELETE is never replayed against a Location) raises
     * {@link GitHubApiException}; an I/O failure stays {@link UncheckedIOException}.
     */
    public int delete(String path) {
        HttpResponse<String> response = execute("DELETE", path, URI.create(baseUri + path), JSON_MEDIA, null);
        int status = response.statusCode();
        if (status / 100 != 2) {
            throw GitHubApiException.of("DELETE", path, response);
        }
        return status;
    }

    /**
     * GraphQL entry point — thread resolution has no REST equivalent. Returns the
     * {@code data} node; throws {@link GitHubApiException} when the response carries
     * top-level {@code errors}.
     */
    public JsonNode postGraphQl(String query, Map<String, Object> variables) {
        URI target = graphQlTarget();
        String path = target.getRawPath();
        try {
            String body = mapper.writeValueAsString(Map.of("query", query, "variables", variables));
            JsonNode response = parse(send("POST", path, target, JSON_MEDIA, body));
            if (!response.path("errors").isEmpty()) {
                throw new GitHubGraphQlException(path, response);
            }
            return response.path("data");
        } catch (JsonProcessingException e) {
            throw new GitHubApiException(0, "POST", path, "request serialization failed: " + e.getMessage());
        }
    }

    /**
     * The GraphQL endpoint does not live under the REST {@code baseUri + path}
     * convention every other call uses. For github.com the API base is
     * {@code https://api.github.com} and GraphQL is the sibling {@code /graphql}.
     * For GitHub Enterprise Server the REST base is {@code https://<host>/api/v3};
     * its GraphQL endpoint is the sibling {@code https://<host>/api/graphql} — NOT
     * a path under {@code /api/v3} — so the {@code /v3} segment is swapped for
     * {@code /graphql} rather than appended to it.
     */
    private URI graphQlTarget() {
        String base = baseUri.toString();
        if (base.endsWith("/api/v3")) {
            return URI.create(base.substring(0, base.length() - "/v3".length()) + "/graphql");
        }
        return URI.create(base + "/graphql");
    }

    private String send(String method, String path, String accept, String jsonBody) {
        return send(method, path, URI.create(baseUri + path), accept, jsonBody);
    }

    /** Overload for targets outside the baseUri+path convention (e.g. {@link #postGraphQl}). */
    private String send(String method, String path, URI initialTarget, String accept, String jsonBody) {
        return send(method, path, initialTarget, accept, jsonBody, false);
    }

    private String send(String method, String path, URI initialTarget, String accept, String jsonBody, boolean originRequired) {
        URI target = initialTarget;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpResponse<String> response = execute(method, path, target, accept, jsonBody);
            int status = response.statusCode();
            if (status / 100 == 3) {
                // Only safe reads follow redirects: replaying a POST against a
                // Location target could double-post a comment.
                if (!"GET".equals(method) && !"HEAD".equals(method)) {
                    throw new GitHubApiException(status, method, path, "redirect on " + method + " refused");
                }
                String location = response.headers().firstValue("Location")
                        .orElseThrow(() -> new GitHubApiException(status, method, path));
                target = redirectTarget(target, location, status, method, path);
                if (originRequired && !sameOrigin(target)) throw new GitHubApiException(status, method, path, "identity redirect left configured origin");
                requireSafeRedirectTarget(target, status, method, path);
                continue;
            }
            if (status / 100 != 2) {
                throw GitHubApiException.of(method, path, response);
            }
            return response.body();
        }
        throw new GitHubApiException(310, method, path); // too many redirects
    }

    /**
     * SSRF guard on redirect hops (security review): a cross-host Location must
     * not point into loopback/link-local/private/unique-local address space.
     * Same-host targets skip the check — the base host is operator config, not
     * attacker data, and dev/test legitimately run against WireMock on localhost.
     */
    /**
     * A malformed {@code Location} ({@code http://}) makes {@link URI#resolve} throw an unchecked
     * {@link IllegalArgumentException}, which would escape past every caller's
     * {@code ScmApiException} handling — no retry classification, no 401/404 degradation, just an
     * unhandled failure. Classify it as this adapter's own exception instead. The header value is
     * deliberately not echoed into the message: it is attacker-influenced and messages get logged.
     */
    private URI redirectTarget(URI current, String location, int status, String method, String path) {
        try {
            return current.resolve(location);
        } catch (IllegalArgumentException e) {
            throw new GitHubApiException(status, method, path, "unparseable redirect target refused");
        }
    }

    private void requireSafeRedirectTarget(URI target, int status, String method, String path) {
        String host = target.getHost();
        if (host == null) {
            throw new GitHubApiException(status, method, path, "redirect without a host refused");
        }
        if (host.equalsIgnoreCase(baseUri.getHost())) {
            return;
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (isPrivateAddress(address)) {
                    throw new GitHubApiException(status, method, path,
                            "redirect to non-public address refused: " + host);
                }
            }
        } catch (UnknownHostException e) {
            throw new UncheckedIOException("GitHub API " + method + " " + path
                    + " redirect target did not resolve", e);
        }
    }

    private static boolean isPrivateAddress(InetAddress address) {
        if (address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isAnyLocalAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        return raw.length == 16 && (raw[0] & 0xFE) == 0xFC; // IPv6 unique-local fc00::/7
    }

<<<<<<< HEAD
    /** Truncated response-body excerpt for error messages — no headers, so no secrets. */
    private static String bodySnippet(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String cleaned = body.replaceAll("\\s+", " ").trim();
        return cleaned.length() <= 500 ? cleaned : cleaned.substring(0, 500) + "...";
    }

    /** GitHub signals rate limits mostly as 403 (+Retry-After / x-ratelimit-remaining: 0), not 429. */
    private static GitHubApiException failure(int status, String method, String path,
                                              HttpResponse<String> response) {
        String snippet = bodySnippet(response.body());
        boolean rateLimited = GitHubLimitHeaders.limited(status, response.headers(), snippet);
        // A failed GET may follow an accepted POST, even when it reports the same limit.
        String message = response.body() == null ? "" : response.body().toLowerCase(java.util.Locale.ROOT);
        boolean content = rateLimited && "POST".equals(method)
                && path.matches("/repos/[^/]+/[^/]+/pulls/[0-9]+/(reviews|comments)")
                && response.headers().allValues("x-ratelimit-remaining").stream().noneMatch("0"::equals)
                && message.contains("secondary rate limit")
                && (message.contains("content creation") || message.contains("content-creation")
                    || message.contains("creating content") || message.contains("create content")
                    || message.contains("creating more content") || message.contains("create more content")
                    || message.contains("creating too much content"));
        return new GitHubApiException(status, method, path, content ? "Content creation limited" : snippet,
                rateLimited, GitHubLimitHeaders.retryAfterSeconds(response.headers()), content);
    }

=======
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa
    private HttpResponse<String> execute(String method, String path, URI target, String accept, String jsonBody) {
        return execute(method, path, target, accept, jsonBody, HttpResponse.BodyHandlers.ofString());
    }

    private <T> HttpResponse<T> execute(String method, String path, URI target, String accept, String jsonBody,
                                        HttpResponse.BodyHandler<T> handler) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                .timeout(limit)
                .header("Accept", accept)
                .header("X-GitHub-Api-Version", API_VERSION);
        if (sameOrigin(target)) {
            builder.header("Authorization", authorization); // pinned to the API host only
        }
        if (jsonBody != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        try {
            // Counted only on the API host: a redirect hop to another host carries no token and is no API request.
            return (sameOrigin(target) ? meter : ForgeApiMeter.NONE).sending(new ForgeApiRequest(method, path),
                    () -> http.send(builder.build(), handler));
        } catch (IOException e) {
            throw new UncheckedIOException("GitHub API " + method + " " + path + " I/O failure", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted calling GitHub API", e);
        }
    }

    private boolean sameOrigin(URI target) {
        return baseUri.getScheme().equalsIgnoreCase(target.getScheme())
                && baseUri.getHost().equalsIgnoreCase(target.getHost())
                && effectivePort(baseUri) == effectivePort(target);
    }

    /** -1 (no explicit port) normalizes to the scheme default, so ":443" still matches. */
    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private JsonNode parse(String body) {
        try {
            return mapper.readTree(body);
        } catch (IOException e) {
            throw new UncheckedIOException("Unparseable GitHub API response", e);
        }
    }
}
