package dev.codespire.orchestrator.provider;

import java.util.Set;

/**
 * Facts about provider types that need no client: which web host a forge's API answers on, which account kinds a
 * context source may use, and what a forge's review header names. Split from {@link ProviderClients}, which builds the
 * adapters; like it, this is where provider names are allowed to appear.
 */
public final class ProviderTypes {

    private ProviderTypes() {
    }

    /**
     * Forges whose review header names the person who acted, not the request's author: GitLab merge request events
     * carry {@code user}, the actor (docs/UNVERIFIED.md, "The dashboard"). GitHub and Bitbucket Cloud events carry the
     * request's author. Drop the entry when the GitLab adapter sends the merge request's author as its own field.
     */
    public static final Set<String> HEADER_NAMES_THE_ACTOR = Set.of("gitlab");

    /** Translate a persisted repository web URL to the account API origin; host aliases live here. */
    public static String repositoryForgeOrigin(String type, String webUrl) {
        String origin = dev.codespire.contract.scm.ForgeOrigin.of(webUrl);
        if ("github".equals(type) && "https://github.com".equals(origin)) return "https://api.github.com";
        if ("bitbucket-cloud".equals(type) && "https://bitbucket.org".equals(origin)) return "https://api.bitbucket.org";
        return origin;
    }

    public static boolean supportsContext(String source, String account) {
        return switch (source) {
            case "jira", "confluence" -> "atlassian".equals(account);
            case "github-issues" -> "github".equals(account);
            case "gitlab-issues" -> "gitlab".equals(account);
            case "code" -> Set.of("github", "gitlab").contains(account);
            default -> false;
        };
    }

    public static boolean supportsContextAuth(String source, String authKind) {
        return switch (source) {
            case "github-issues", "gitlab-issues", "code" -> "bearer".equals(authKind);
            default -> Set.of("basic", "bearer").contains(authKind);
        };
    }
}
