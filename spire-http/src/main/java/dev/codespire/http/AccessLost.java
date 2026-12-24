package dev.codespire.http;

import dev.codespire.http.usage.GitHubLimitHeaders;
import java.net.http.HttpResponse;

/**
 * Marks a failure that the API itself gave because this credential may not see the resource: 401, 404, 410, or a 403 that is
 * no rate limit. GitHub answers 410 for the issues of a repository that has them switched off, and for a deleted issue. A 429,
 * a server fault and a call with no answer say nothing about access and are not marked.
 *
 * <p>The mark is a suppressed exception, so each adapter keeps its own exception type, with or without a cause.
 */
public final class AccessLost extends RuntimeException {

    private AccessLost(int status) {
        super("The API refused access with HTTP " + status, null, false, false);
    }

    /** Whether {@code failure}, as a client of this module threw it, is a refusal of access. */
    public static boolean causedBy(Throwable failure) {
        for (Throwable mark : failure.getSuppressed()) {
            if (mark instanceof AccessLost) {
                return true;
            }
        }
        return false;
    }

    static RuntimeException marked(RuntimeException failure, HttpResponse<String> response) {
        int status = response.statusCode();
        boolean refused = status == 401 || status == 403 || status == 404 || status == 410;
        if (refused && !GitHubLimitHeaders.limited(status, response.headers(), response.body())) {
            failure.addSuppressed(new AccessLost(status));
        }
        return failure;
    }
}
