package dev.codespire.http;

import dev.codespire.http.usage.GitHubLimitHeaders;
import java.net.http.HttpResponse;
import java.util.OptionalInt;

/**
 * Marks a failure that the API itself gave because this credential may not see the resource: 401, 404, or a 403 that is no
 * rate limit. A 410 is marked apart, because what it says depends on what was read ({@link #ofTickets}). A 429, a server
 * fault and a call with no answer say nothing about access and are not marked.
 *
 * <p>The mark is a suppressed exception, so each adapter keeps its own exception type, with or without a cause.
 */
public final class AccessLost extends RuntimeException {

    private static final int GONE = 410;
    private final int status;
    private final int redirects;

    private AccessLost(int status, int redirects) {
        super("The API refused access with HTTP " + status, null, false, false);
        this.status = status;
        this.redirects = redirects;
    }

    /** Whether {@code failure}, as a client of this module threw it, is a refusal of access. A 410 is none here. */
    public static boolean causedBy(Throwable failure) {
        AccessLost mark = markOf(failure);
        return mark != null && mark.status != GONE;
    }

    /**
     * The same for a read of one ticket or of the ticket list, and only for those: there a 410 is a refusal too. GitHub gives
     * it for the issues of a repository that has them switched off, and for a deleted issue.
     */
    public static boolean ofTickets(Throwable failure) {
        return markOf(failure) != null;
    }

    /** Only 404 or 410 on the original ticket request. A redirect target can refuse access for its own reasons. */
    public static OptionalInt ticketRefusalStatus(Throwable failure) {
        AccessLost mark = markOf(failure);
        if (mark == null || mark.redirects != 0 || (mark.status != 404 && mark.status != GONE)) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(mark.status);
    }

    private static AccessLost markOf(Throwable failure) {
        for (Throwable mark : failure.getSuppressed()) {
            if (mark instanceof AccessLost lost) {
                return lost;
            }
        }
        return null;
    }

    static RuntimeException marked(RuntimeException failure, HttpResponse<String> response, int redirects) {
        int status = response.statusCode();
        boolean refused = status == 401 || status == 403 || status == 404 || status == GONE;
        if (refused && !GitHubLimitHeaders.limited(status, response.headers(), response.body())) {
            failure.addSuppressed(new AccessLost(status, redirects));
        }
        return failure;
    }
}
