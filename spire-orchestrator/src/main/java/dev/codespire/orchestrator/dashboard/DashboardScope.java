package dev.codespire.orchestrator.dashboard;

import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Which repository, or all of them. A registered repository is named by {@code repositoryId}. A repository recorded
 * before registration (its rows' id is null) is named by its coordinates and its {@code origin}: two forges can each
 * hold {@code group/app}, and the history bridge leaves both unlinked when it sees more than one origin. Such a row's
 * origin is the scheme and host of its pull request address; a run carries no address, so its origin is null.
 */
public record DashboardScope(String providerType, String workspace, String slug, String repositoryId, String origin) {

    static final DashboardScope ALL = new DashboardScope(null, null, null, null, null);

    /**
     * The origin of a pull request address in one spelling: an http(s) scheme and host in lower case, without the
     * default port, so {@code https://Git.Example:443} and {@code https://git.example} are one forge. An address with
     * user information in it (credentials) has no origin: it is never grouped by, sent to the page or put in a link.
     */
    static final String URL_ORIGIN = """
            regexp_replace(regexp_replace(
                substring(lower(%s.html_url) FROM '^https?://[^/?#@]+(?=[/?#]|$)'),
                '^(https://[^/]+):443

    boolean all() {
        return workspace == null && repositoryId == null;
    }

    static DashboardScope registered(String repositoryId) {
        return new DashboardScope(null, null, null, repositoryId, null);
    }

    /** The condition on a {@code review_status} alias, whose pull request address gives an unregistered origin. */
    String reviewCondition(String a) {
        return condition(a, URL_ORIGIN.formatted(a));
    }

    /** The condition on a {@code factory_run} alias: no address, so an unregistered run's origin is null. */
    String runCondition(String a) {
        return condition(a, "CAST(NULL AS text)");
    }

    private String condition(String a, String originExpression) {
        if (all()) {
            return "";
        }
        if (repositoryId != null) {
            return " AND " + a + ".repository_id = CAST(? AS uuid) ";
        }
        return " AND " + a + ".repository_id IS NULL AND " + a + ".provider_type = ? AND " + a + ".workspace = ?"
                + " AND " + a + ".slug = ? AND " + originExpression + " IS NOT DISTINCT FROM CAST(? AS text) ";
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
, '\\1'), '^(http://[^/]+):80

    boolean all() {
        return workspace == null && repositoryId == null;
    }

    static DashboardScope registered(String repositoryId) {
        return new DashboardScope(null, null, null, repositoryId, null);
    }

    /** The condition on a {@code review_status} alias, whose pull request address gives an unregistered origin. */
    String reviewCondition(String a) {
        return condition(a, URL_ORIGIN.formatted(a));
    }

    /** The condition on a {@code factory_run} alias: no address, so an unregistered run's origin is null. */
    String runCondition(String a) {
        return condition(a, "CAST(NULL AS text)");
    }

    private String condition(String a, String originExpression) {
        if (all()) {
            return "";
        }
        if (repositoryId != null) {
            return " AND " + a + ".repository_id = CAST(? AS uuid) ";
        }
        return " AND " + a + ".repository_id IS NULL AND " + a + ".provider_type = ? AND " + a + ".workspace = ?"
                + " AND " + a + ".slug = ? AND " + originExpression + " IS NOT DISTINCT FROM CAST(? AS text) ";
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
, '\\1')""";

    boolean all() {
        return workspace == null && repositoryId == null;
    }

    static DashboardScope registered(String repositoryId) {
        return new DashboardScope(null, null, null, repositoryId, null);
    }

    /** The condition on a {@code review_status} alias, whose pull request address gives an unregistered origin. */
    String reviewCondition(String a) {
        return condition(a, URL_ORIGIN.formatted(a));
    }

    /** The condition on a {@code factory_run} alias: no address, so an unregistered run's origin is null. */
    String runCondition(String a) {
        return condition(a, "CAST(NULL AS text)");
    }

    private String condition(String a, String originExpression) {
        if (all()) {
            return "";
        }
        if (repositoryId != null) {
            return " AND " + a + ".repository_id = CAST(? AS uuid) ";
        }
        return " AND " + a + ".repository_id IS NULL AND " + a + ".provider_type = ? AND " + a + ".workspace = ?"
                + " AND " + a + ".slug = ? AND " + originExpression + " IS NOT DISTINCT FROM CAST(? AS text) ";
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
