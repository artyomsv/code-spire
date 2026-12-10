package dev.codespire.orchestrator.dashboard;

import java.net.URI;
import java.net.URISyntaxException;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Locale;

/**
 * Which repository, or all of them. A registered repository is named by {@code repositoryId}. A repository recorded
 * before registration (its rows' id is null) is named by its coordinates and its {@code origin}: two forges can each
 * hold {@code group/app}, and the history bridge leaves both unlinked when it sees more than one origin. Such a row's
 * origin is the scheme and host of its pull request address; a run carries no address, so its origin is null.
 */
public record DashboardScope(String providerType, String workspace, String slug, String repositoryId, String origin) {

    static final DashboardScope ALL = new DashboardScope(null, null, null, null, null);

    /**
     * The origin of a pull request address in one spelling: an http(s) scheme and host in lower case, the port without
     * leading zeros and without the default port or an empty one, so {@code https://Git.Example:0443},
     * {@code https://git.example:} and {@code https://git.example} are one forge. An address with user information in
     * it (credentials) has no origin: it is never grouped by, sent to the page or put in a link.
     * {@link #canonicalOrigin} is the same rule for an origin a request names.
     */
    static final String URL_ORIGIN = """
            regexp_replace(regexp_replace(regexp_replace(regexp_replace(
                substring(lower(%s.html_url) FROM '^https?://[^/?#@]+(?=[/?#]|$)'),
                ':$', ''), ':0+([0-9]+)$', ':\\1'), '^(https://[^/]+):443$', '\\1'), '^(http://[^/]+):80$', '\\1')""";

    /** An origin as {@link #URL_ORIGIN} spells it, or null when it is not a bare http(s) origin without credentials. */
    static String canonicalOrigin(String value) {
        URI uri;
        try {
            uri = new URI(value.trim());
        } catch (URISyntaxException unreadable) {
            return null;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean bare = uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && (uri.getRawPath() == null || uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"));
        if (!(scheme.equals("http") || scheme.equals("https")) || uri.getHost() == null || !bare) {
            return null;
        }
        int port = uri.getPort();
        boolean defaultPort = port == -1 || port == (scheme.equals("https") ? 443 : 80);
        return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + (defaultPort ? "" : ":" + port);
    }

    boolean all() {
        return workspace == null && repositoryId == null;
    }

    static DashboardScope registered(String repositoryId) {
        return new DashboardScope(null, null, null, repositoryId, null);
    }

    /** The condition on a {@code review_status} alias, whose pull request address gives an unregistered origin. */
    String reviewCondition(String a) {
        return condition(a, URL_ORIGIN.formatted(a) + " IS NOT DISTINCT FROM CAST(? AS text)");
    }

    /**
     * The condition on a {@code factory_run} alias. A run has no address, so an unregistered run's origin is unknown:
     * it is in the scope with no origin, the row the repository list puts it in, and in no named forge's.
     */
    String runCondition(String a) {
        return condition(a, "CAST(NULL AS text) IS NOT DISTINCT FROM CAST(? AS text)");
    }

    /** {@code originClause} binds the scope's origin once. */
    private String condition(String a, String originClause) {
        if (all()) {
            return "";
        }
        if (repositoryId != null) {
            return " AND " + a + ".repository_id = CAST(? AS uuid) ";
        }
        return " AND " + a + ".repository_id IS NULL AND " + a + ".provider_type = ? AND " + a + ".workspace = ?"
                + " AND " + a + ".slug = ? AND " + originClause + " ";
    }

    int bind(PreparedStatement ps, int start) throws SQLException {
        int i = start;
        if (repositoryId != null) {
            ps.setString(i++, repositoryId);
        } else if (!all()) {
            ps.setString(i++, providerType);
            ps.setString(i++, workspace);
            ps.setString(i++, slug);
            ps.setString(i++, origin);
        }
        return i;
    }
}
