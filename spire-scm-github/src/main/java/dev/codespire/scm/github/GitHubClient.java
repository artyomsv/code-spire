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
import java.net.URI;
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
    static final int MAX_REDIRECTS = 3;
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

    /** Read a bounded job-log tail, allowing five seconds after successful headers. */
    public LogTail getTail(String path, int maxBytes) {
        return getTail(path, maxBytes, BodyTail.DEADLINE);
    }

    LogTail getTail(String path, int maxBytes, Duration deadline) {
        return getTail(path, maxBytes, new GitHubLogDownload.Limits(deadline, BodyTail.BODY_LIMIT));
    }

    LogTail getTail(String path, int maxBytes, GitHubLogDownload.Limits limits) {
        return getTail(path, maxBytes, limits, "unknown");
    }

    LogTail getTail(String path, int maxBytes, GitHubLogDownload.Limits limits, String jobId) {
        return new GitHubLogDownload(this, path, limits, jobId).read(maxBytes);
    }

    HttpResponse<InputStream> logResponse(GitHubLogDownload download, URI target, Duration left) {
        GitHubClient bounded = left.compareTo(limit) < 0 ? withRequestLimit(left) : this;
        return bounded.execute("GET", download.path(), target, JSON_MEDIA, null, download);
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
                GitHubRedirects redirects = new GitHubRedirects(baseUri, method, path);
                target = redirects.resolveLocation(target, response);
                if (originRequired && !sameOrigin(target)) throw new GitHubApiException(status, method, path, "identity redirect left configured origin");
                redirects.requireSafeRedirectTarget(target, status);
                continue;
            }
            if (status / 100 != 2) {
                throw GitHubApiException.of(method, path, response);
            }
            return response.body();
        }
        throw new GitHubApiException(310, method, path); // too many redirects
    }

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
