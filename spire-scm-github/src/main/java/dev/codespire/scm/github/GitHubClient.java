package dev.codespire.scm.github;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.http.usage.ForgeApiMeter;
import dev.codespire.http.usage.GitHubLimitHeaders;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
    private static final int FORBIDDEN = 403;

    /** The most a tail read takes from the network, so a huge log cannot hold a diff-fetch. */
    static final long MAX_TAIL_READ_BYTES = 16L * 1024 * 1024;

    /** The longest a tail read may take, redirects and body together. */
    static final Duration TAIL_DEADLINE = Duration.ofSeconds(30);

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final URI baseUri;
    private final String authorization;
    private final ForgeApiMeter meter;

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
    }

    public JsonNode getJson(String path) {
        return parse(send("GET", path, JSON_MEDIA, null));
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
     * never to the storage host a log redirects to. At most {@link #MAX_TAIL_READ_BYTES} are read, within
     * {@link #TAIL_DEADLINE} for the whole read; a longer body gives the tail of what was read, marked as not the end.
     * A non-2xx answer throws {@link GitHubApiException} with its status; a read past the deadline throws one with
     * status 408.
     */
    public Tail getTail(String path, int maxBytes) {
        return getTail(path, maxBytes, TAIL_DEADLINE);
    }

    /** {@link #getTail(String, int)} with another deadline, for tests. */
    Tail getTail(String path, int maxBytes, Duration deadline) {
        long end = System.nanoTime() + deadline.toNanos();
        URI target = URI.create(baseUri + path);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpResponse<InputStream> response = execute("GET", path, target, JSON_MEDIA, null,
                    HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            if (status / 100 == 3) {
                closeQuietly(response.body());
                String location = response.headers().firstValue("Location")
                        .orElseThrow(() -> new GitHubApiException(status, "GET", path));
                target = redirectTarget(target, location, status, "GET", path);
                requireSafeRedirectTarget(target, status, "GET", path);
                continue;
            }
            if (status / 100 != 2) {
                closeQuietly(response.body());
                throw new GitHubApiException(status, "GET", path);
            }
            return tailWithin(response.body(), maxBytes, end, path);
        }
        throw new GitHubApiException(310, "GET", path); // too many redirects
    }

    /**
     * The body's tail, read on its own thread so the deadline holds while a read blocks: a request timeout bounds only
     * the wait for the headers, and a host that sends them and then stalls would hold the diff-fetch for good (review
     * of PR #493). At the deadline the stream is closed, which ends the blocked read.
     */
    private static Tail tailWithin(InputStream body, int maxBytes, long endNanos, String path) {
        CompletableFuture<Tail> read = new CompletableFuture<>();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (InputStream in = body) {
                read.complete(tail(in, maxBytes, MAX_TAIL_READ_BYTES));
            } catch (IOException | RuntimeException e) {
                read.completeExceptionally(e);
            }
        });
        try {
            return read.get(Math.max(0, endNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            closeQuietly(body);
            reader.interrupt();
            throw new GitHubApiException(408, "GET", path, "the body was not read within its deadline");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closeQuietly(body);
            throw new IllegalStateException("Interrupted reading GitHub API GET " + path, e);
        } catch (ExecutionException e) {
            throw new UncheckedIOException("GitHub API GET " + path + " I/O failure",
                    e.getCause() instanceof IOException io ? io : new IOException(e.getCause()));
        }
    }

    /**
     * The end of a body as far as it was read.
     *
     * @param text       the last bytes read, as UTF-8, a character the cut split dropped
     * @param reachedEnd true when the body ended within the read cap; false when the cap stopped the read first
     */
    public record Tail(String text, boolean reachedEnd) {
    }

    /** The last {@code maxBytes} of the first {@code maxRead} bytes of a stream, and whether that was its end. */
    static Tail tail(InputStream in, int maxBytes, long maxRead) throws IOException {
        byte[] ring = new byte[Math.max(1, maxBytes)];
        byte[] chunk = new byte[8192];
        long total = 0;
        int n;
        boolean ended = false;
        while (total < maxRead) {
            n = in.read(chunk, 0, (int) Math.min(chunk.length, maxRead - total));
            if (n == -1) {
                ended = true;
                break;
            }
            for (int i = 0; i < n; i++) {
                ring[(int) ((total + i) % ring.length)] = chunk[i];
            }
            total += n;
        }
        if (!ended) {
            // Exactly at the cap: one more byte says whether the body went on.
            ended = in.read() == -1;
        }
        int kept = (int) Math.min(total, ring.length);
        byte[] out = new byte[kept];
        int start = (int) ((total - kept) % ring.length);
        for (int i = 0; i < kept; i++) {
            out[i] = ring[(start + i) % ring.length];
        }
        int skip = 0;
        if (total > kept) {
            // The cut may fall inside a character: skip its continuation bytes.
            while (skip < out.length && (out[skip] & 0xC0) == 0x80) {
                skip++;
            }
        }
        return new Tail(new String(out, skip, out.length - skip, StandardCharsets.UTF_8), ended);
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // The answer is already decided by its status; a failed close changes nothing.
        }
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
            throw failure(status, "DELETE", path, response);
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
            JsonNode errors = response.path("errors");
            if (!errors.isEmpty()) {
                throw new GitHubGraphQlException(path, errors);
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
                throw failure(status, method, path, response);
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
        return new GitHubApiException(status, method, path, snippet, rateLimited,
                GitHubLimitHeaders.retryAfterSeconds(response.headers()));
    }

    private HttpResponse<String> execute(String method, String path, URI target, String accept, String jsonBody) {
        return execute(method, path, target, accept, jsonBody, HttpResponse.BodyHandlers.ofString());
    }

    private <T> HttpResponse<T> execute(String method, String path, URI target, String accept, String jsonBody,
                                        HttpResponse.BodyHandler<T> handler) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                .timeout(TIMEOUT)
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
            HttpResponse<T> response = http.send(builder.build(), handler);
            report(method, path, target, response);
            return response;
        } catch (IOException e) {
            if (sameOrigin(target)) {
                meter.recordNoResponse(method, path);
            }
            throw new UncheckedIOException("GitHub API " + method + " " + path + " I/O failure", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted calling GitHub API", e);
        }
    }

    /**
     * Counts a request the API host answered. A redirect hop to another host carries no token and is not an API
     * request, so it is not counted. Only a refused request's body is read for the words of a rate limit.
     */
    private <T> void report(String method, String path, URI target, HttpResponse<T> response) {
        if (!sameOrigin(target)) {
            return;
        }
        int status = response.statusCode();
        boolean refusedWithText = status == FORBIDDEN && response.body() instanceof String;
        meter.record(method, path, status, response.headers(),
                refusedWithText ? bodySnippet((String) response.body()) : "");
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
