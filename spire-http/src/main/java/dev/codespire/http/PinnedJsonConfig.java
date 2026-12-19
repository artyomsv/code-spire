package dev.codespire.http;

import dev.codespire.http.usage.ForgeApiMeter;
import java.util.Map;

/**
 * What the shared client needs to talk to one API host.
 *
 * @param apiName                 name used in I/O-failure messages ("Jira API", "GitHub API")
 * @param baseUrl                 API root; a trailing slash is trimmed
 * @param authorization           the finished {@code Authorization} header value — the adapter builds
 *                                it, so basic/bearer/token schemes stay the adapter's business
 * @param headers                 additional request headers, e.g. {@code Accept} and an API version
 * @param rejectedCredentialHint  what to tell the operator when a 2xx arrives that is not JSON, which
 *                                means the request reached a sign-in page
 * @param meter                   where each request to the API's own origin is reported; never null
 */
public record PinnedJsonConfig(String apiName, String baseUrl, String authorization,
                               Map<String, String> headers, String rejectedCredentialHint, ForgeApiMeter meter) {

    public PinnedJsonConfig {
        require(apiName, "apiName");
        require(baseUrl, "baseUrl");
        require(authorization, "authorization");
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        meter = meter == null ? ForgeApiMeter.NONE : meter;
    }

    /** A connection whose requests are not counted. */
    public PinnedJsonConfig(String apiName, String baseUrl, String authorization,
                            Map<String, String> headers, String rejectedCredentialHint) {
        this(apiName, baseUrl, authorization, headers, rejectedCredentialHint, ForgeApiMeter.NONE);
    }

    /** The same connection, with its requests reported to {@code meter}. */
    public PinnedJsonConfig withMeter(ForgeApiMeter meter) {
        return new PinnedJsonConfig(apiName, baseUrl, authorization, headers, rejectedCredentialHint, meter);
    }

    private static void require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("PinnedJsonConfig '" + name + "' is required");
        }
    }
}
