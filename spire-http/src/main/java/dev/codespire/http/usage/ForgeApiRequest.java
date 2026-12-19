package dev.codespire.http.usage;

/**
 * What was asked of a forge API: the HTTP method and the path below the API root. The path may hold names and a
 * query string; the meter turns it into a template before anything is counted.
 */
public record ForgeApiRequest(String method, String path) {
}
