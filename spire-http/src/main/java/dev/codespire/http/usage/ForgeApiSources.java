package dev.codespire.http.usage;

import java.net.URI;
import java.util.Locale;

/**
 * The account a forge counts a request against, as one string: the API host and the forge's own user id. The token
 * is never part of it. Two services build the same string for the same account without sharing a database.
 */
public final class ForgeApiSources {

    public static final String SCM_PREFIX = "scm|";
    public static final String CONTEXT_PREFIX = "context|";
    public static final String UNIDENTIFIED_PREFIX = "unidentified|";
    private static final String UNKNOWN_HOST = "unknown-host";

    private ForgeApiSources() {
    }

    /** A call made with an SCM account's token; an account whose bot id is not known yet is unidentified. */
    public static String scm(String baseUrl, String botAccountId) {
        return isBlank(botAccountId) ? unidentified(baseUrl) : SCM_PREFIX + host(baseUrl) + "|" + botAccountId.strip();
    }

    /** A call made with a context provider's key. */
    public static String context(String baseUrl, String providerId) {
        return isBlank(providerId) ? unidentified(baseUrl) : CONTEXT_PREFIX + host(baseUrl) + "|" + providerId.strip();
    }

    public static String unidentified(String baseUrl) {
        return UNIDENTIFIED_PREFIX + host(baseUrl);
    }

    public static boolean isUnidentified(String source) {
        return source != null && source.startsWith(UNIDENTIFIED_PREFIX);
    }

    /** The host in lower case, with the port only when the URL names one. */
    public static String host(String baseUrl) {
        if (baseUrl == null) {
            return UNKNOWN_HOST;
        }
        try {
            URI uri = URI.create(baseUrl.strip());
            if (uri.getHost() == null) {
                return UNKNOWN_HOST;
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            return uri.getPort() == -1 ? host : host + ":" + uri.getPort();
        } catch (IllegalArgumentException unreadable) {
            return UNKNOWN_HOST;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
