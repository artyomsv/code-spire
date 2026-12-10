package dev.codespire.orchestrator.dashboard;

import dev.codespire.orchestrator.dashboard.DashboardQueries.Read;
import dev.codespire.orchestrator.provider.ProviderClients;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.SQLException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * PR authors by the pull requests reviewed in a window. Per-author activity is performance data (ADR-027,
 * docs/SECURITY.md), so {@link DashboardResource} asks for it for an admin only.
 *
 * <p>One person is one forge, one origin and one stable author id: two self-hosted forges can each have an account 42.
 * A registered review has its registry's origin; an older one takes the origin of its pull request's address, as
 * {@code RepositoryHistoryBridge} derives it. A review whose origin or author id is unknown is left out: the id could
 * be another forge's person, and a bare handle another account's. So is a forge whose header names the person who
 * acted rather than the request's author ({@code ProviderClients.HEADER_NAMES_THE_ACTOR}); ranking it would credit a
 * collaborator's push with someone else's request.
 */
@ApplicationScoped
public class DashboardAuthorQueries {

    /** {@code key} names the person (forge, origin, stable id); {@code author} is only the name to show. */
    public record AuthorUse(String key, String author, long pullRequests, long rounds) {
    }

    /**
     * Groups by everything the key is made of; Java derives the origin, merges and ranks. A row with no stable author
     * id is left out: a handle can pass to another account. So is a forge whose header names the actor.
     */
    private static final String BY_AUTHOR = """
            SELECT provider_type, forge_origin, %s AS url_origin, author_id AS person,
                   MAX(author) AS author, COUNT(DISTINCT subject_id) AS prs, COUNT(DISTINCT round) AS rounds
              FROM ch WHERE round IS NOT NULL AND author IS NOT NULL AND author <> ''
               AND author_id IS NOT NULL AND author_id <> '' AND provider_type NOT IN (%s)
             GROUP BY 1, 2, 3, 4
            """.formatted(DashboardScope.URL_ORIGIN.formatted("ch"), quoted(ProviderClients.HEADER_NAMES_THE_ACTOR));

    private record Group(String providerType, String origin, String person, String author, long prs, long rounds) {
    }

    public List<AuthorUse> authors(Read read, int limit) throws SQLException {
        String sql = DashboardQueries.charges(read.window().scope()) + BY_AUTHOR;
        List<Group> groups = DashboardQueries.query(read, sql, rs -> new Group(rs.getString("provider_type"),
                origin(rs.getString("provider_type"), rs.getString("forge_origin"), rs.getString("url_origin")),
                rs.getString("person"), rs.getString("author"), rs.getLong("prs"), rs.getLong("rounds")));
        return merge(groups.stream().filter(g -> g.origin() != null).toList()).values().stream()
                .sorted(Comparator.comparingLong(AuthorUse::pullRequests).reversed().thenComparing(AuthorUse::author))
                .limit(limit).toList();
    }

    /** A review belongs to one group only, so the merged counts of one person are sums. */
    private static Map<String, AuthorUse> merge(List<Group> groups) {
        Map<String, AuthorUse> people = new LinkedHashMap<>();
        for (Group g : groups) {
            String key = g.providerType() + ":" + g.origin() + ":" + g.person();
            people.merge(key, new AuthorUse(key, g.author(), g.prs(), g.rounds()), (a, b) -> new AuthorUse(key,
                    a.author(), a.pullRequests() + b.pullRequests(), a.rounds() + b.rounds()));
        }
        return people;
    }

    /** Constant forge types as SQL literals; never a request's text. */
    private static String quoted(Set<String> types) {
        return types.stream().sorted().map(t -> "'" + t.replace("'", "''") + "'").collect(Collectors.joining(", "));
    }

    /** The registry's origin, else the pull request address's; null when neither is known. */
    static String origin(String providerType, String forgeOrigin, String urlOrigin) {
        if (forgeOrigin != null) {
            return forgeOrigin;
        }
        if (urlOrigin == null) {
            return null;
        }
        try {
            return ProviderClients.repositoryForgeOrigin(providerType, urlOrigin);
        } catch (IllegalArgumentException unreadable) {
            return null;
        }
    }
}
