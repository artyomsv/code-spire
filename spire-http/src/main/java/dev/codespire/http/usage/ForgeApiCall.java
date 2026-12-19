package dev.codespire.http.usage;

import java.time.Instant;

/**
 * One request to a forge API and its answer, with nothing that names a repository, a branch or a person: the path is
 * a template, and the source is the account the forge counts the request against.
 *
 * @param status            the HTTP status, 0 when no response arrived
 * @param snapshot          the limit bucket the response reported, null when it reported none
 * @param retryAfterSeconds the response's Retry-After, null when absent
 */
public record ForgeApiCall(String source, String method, String pathTemplate, int status, boolean limited,
                           LimitSnapshot snapshot, Integer retryAfterSeconds, Instant at) {
}
