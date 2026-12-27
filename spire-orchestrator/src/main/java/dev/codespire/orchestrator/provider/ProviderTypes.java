package dev.codespire.orchestrator.provider;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;
import java.util.regex.Pattern;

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

    /** A comment id as the two forges below write it; anything else never becomes part of an address. */
    private static final Pattern COMMENT_ID = Pattern.compile("[0-9]{1,20}");

    /**
     * The web address of one inline comment of a pull request, or null when there is none to give. {@code pullRequestUrl}
     * is the address the forge reported. A GitLab thread is a discussion id, and its pages are addressed by note id,
     * so a GitLab finding has no link of its own (docs/UNVERIFIED.md, "The review on the work item page").
     */
    public static String commentUrl(String type, String pullRequestUrl, String threadRef) {
        String page = webLink(pullRequestUrl);
        if (type == null || page == null || page.contains("#") || page.contains("?") || threadRef == null
                || !COMMENT_ID.matcher(threadRef).matches()) {
            return null;
        }
        String base = page.endsWith("/") ? page.substring(0, page.length() - 1) : page;
        return switch (type) {
            case "github" -> base + "#discussion_r" + threadRef;
            case "bitbucket-cloud" -> base + "/_/diff#comment-" + threadRef;
            default -> null;
        };
    }

    /** {@code url} when it is an absolute http or https address, else null: it becomes a link on a screen. */
    public static String webLink(String url) {
        if (url == null) return null;
        try {
            URI address = new URI(url);
            boolean web = "http".equalsIgnoreCase(address.getScheme()) || "https".equalsIgnoreCase(address.getScheme());
            return web && address.getAuthority() != null ? url : null;
        } catch (URISyntaxException notAnAddress) {
            return null;
        }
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
