package dev.codespire.http.usage;

import java.net.http.HttpHeaders;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds response headers from name and value pairs. */
final class TestHeaders {

    private TestHeaders() {
    }

    static HttpHeaders of(String... pairs) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], List.of(pairs[i + 1]));
        }
        return HttpHeaders.of(map, (name, value) -> true);
    }

    static HttpHeaders coreBucket(long remaining) {
        return of("x-ratelimit-resource", "core", "x-ratelimit-limit", "5000",
                "x-ratelimit-remaining", Long.toString(remaining), "x-ratelimit-used", Long.toString(5000 - remaining),
                "x-ratelimit-reset", "1797000000");
    }
}
