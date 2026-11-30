package dev.codespire.runtime.k8s;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * What an image reference says: where the registry is, what repository, and which tag or digest.
 *
 * <p>A tag must be named and must not be {@code latest}: the arm reads a pin, never a floating name.
 */
record ImageReference(String registryHost, String repository, String repositoryAsWritten, String reference,
        boolean digestPinned) {

    private static final String DOCKER_HUB = "docker.io";

    private static final String DOCKER_HUB_API = "registry-1.docker.io";

    private static final Set<String> DOCKER_HUB_ALIASES = Set.of(DOCKER_HUB, "index.docker.io", DOCKER_HUB_API);

    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private static final String DIGEST_MARK = "@sha256:";

    private static final String LATEST = "latest";

    static ImageReference parse(String image) {
        if (image == null || image.isBlank()) {
            throw new IllegalArgumentException("An image reference is required");
        }
        int at = image.indexOf(DIGEST_MARK);
        if (at == 0) {
            // Otherwise "@sha256:..." would read as the tag of a repository named "@sha256".
            throw new IllegalArgumentException("The image " + image + " names a digest but no repository");
        }
        if (at > 0) {
            return byDigest(withoutTag(image.substring(0, at)), image.substring(at + 1));
        }
        int slash = image.lastIndexOf('/');
        int colon = image.lastIndexOf(':');
        // A colon before the last slash is a registry port ("localhost:5000/agent"), not a tag.
        if (colon <= slash) {
            throw new IllegalArgumentException("The image " + image + " has no tag: name a version or a digest");
        }
        String tag = image.substring(colon + 1);
        if (tag.isEmpty() || tag.equals(LATEST)) {
            throw new IllegalArgumentException("The image " + image + " uses a floating tag: name a version or a digest");
        }
        return byTag(image.substring(0, colon), tag);
    }

    /** {@code name:tag@sha256:...} pulls by the digest; the tag is dropped. */
    private static String withoutTag(String name) {
        int slash = name.lastIndexOf('/');
        int colon = name.lastIndexOf(':');
        return colon > slash ? name.substring(0, colon) : name;
    }

    private static ImageReference byDigest(String name, String digest) {
        Location location = Location.of(name);
        return new ImageReference(location.host(), location.path(), name, digest, true);
    }

    private static ImageReference byTag(String name, String tag) {
        Location location = Location.of(name);
        return new ImageReference(location.host(), location.path(), name, tag, false);
    }

    /** Where a repository name says the image is: its registry host (Docker Hub when it names none) and path. */
    private record Location(String host, String path) {

        static Location of(String name) {
            int slash = name.indexOf('/');
            String first = slash < 0 ? "" : name.substring(0, slash);
            boolean hasHost = slash > 0 && (first.contains(".") || first.contains(":") || first.equals("localhost"));
            String host = hasHost ? first : DOCKER_HUB;
            String path = hasHost ? name.substring(slash + 1) : name;
            if (DOCKER_HUB_ALIASES.contains(host.toLowerCase(Locale.ROOT))) {
                host = DOCKER_HUB;
            }
            if (host.equals(DOCKER_HUB) && !path.contains("/")) {
                path = "library/" + path;
            }
            return new Location(host, path);
        }
    }

    String apiHost() {
        return registryHost.equals(DOCKER_HUB) ? DOCKER_HUB_API : registryHost;
    }

    /** A local registry is spoken to in plain HTTP, as Docker does; every other one over HTTPS. */
    String scheme() {
        return isLoopbackHost(registryHost) ? "http" : "https";
    }

    /** The image as a failure message names it: repository and tag or digest, never a reply. */
    String named() {
        return repositoryAsWritten + ":" + reference;
    }

    /** True only for exactly localhost, 127.0.0.1 or [::1], with or without a port; never a name that starts with one. */
    static boolean isLoopbackHost(String hostAndPort) {
        try {
            String host = URI.create("//" + hostAndPort).getHost();
            return host != null && LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** A credential may travel to a token realm only over HTTPS, or to a loopback host. */
    static boolean mayCarryCredential(URI realm) {
        String scheme = realm.getScheme() == null ? "" : realm.getScheme().toLowerCase(Locale.ROOT);
        if (scheme.equals("https")) {
            return true;
        }
        return scheme.equals("http") && realm.getHost() != null
                && LOOPBACK_HOSTS.contains(realm.getHost().toLowerCase(Locale.ROOT));
    }
}
