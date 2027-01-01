package dev.codespire.imagestore;

import dev.codespire.contract.work.ToolBlock;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * Where a registry keeps images: its host, with a port when it has one, and a path before the name of each image. It is
 * always called over HTTPS.
 *
 * @param pathPrefix without a slash at either end; empty when images are at the top
 */
public record RegistryAddress(String host, String pathPrefix) {

    private static final String ANY_DIGEST = "@sha256:" + "0".repeat(64);

    private static final String DOCKER_HUB_API = "registry-1.docker.io";

    private static final Set<String> DOCKER_HUB = Set.of("docker.io", "index.docker.io", DOCKER_HUB_API);

    private static final String HTTPS_PORT = ":443";

    private static final int HIGHEST_PORT = 65_535;

    /** A registry counts the repository, and an older runtime counts the host with it. The shorter room fits both. */
    private static final int LONGEST_NAME = 255;

    public RegistryAddress {
        // The rule for an image name decides, so an address that is accepted here always gives a name that can be pulled.
        if (host == null || pathPrefix == null || !isName(nameIn(host, pathPrefix, ImageStore.IMAGE))
                || host.indexOf('/') >= 0 || !canBeCalled(host)) {
            throw new IllegalArgumentException("A registry has a host name, and a path of lower-case names or none");
        }
        host = withoutThePortOfDockerHub(host.toLowerCase(Locale.ROOT));
    }

    public static RegistryAddress of(String host, String pathPrefix) {
        return new RegistryAddress(host, pathPrefix);
    }

    /** Docker Hub keeps each image under the name of an account, and refuses one at the top. */
    public boolean lacksAnAccount() {
        return pathPrefix.isEmpty() && DOCKER_HUB.contains(host);
    }

    /** The host that answers the registry API. For Docker Hub it is another one than the host in the name of an image. */
    static String apiHost(String host) {
        String registry = withoutThePortOfDockerHub(host);
        return DOCKER_HUB.contains(registry) ? DOCKER_HUB_API : registry;
    }

    /** With a port a container runtime takes the host for another registry, and then it asks the wrong one. */
    private static String withoutThePortOfDockerHub(String host) {
        if (!host.endsWith(HTTPS_PORT)) {
            return host;
        }
        String name = host.substring(0, host.length() - HTTPS_PORT.length());
        return DOCKER_HUB.contains(name) ? name : host;
    }

    /** The repository of an image, as the registry's API names it. */
    String repository(String image) {
        return pathPrefix.isEmpty() ? image : pathPrefix + "/" + image;
    }

    /** The name of an image in this registry, as a container runtime takes it. */
    String reference(String image, String digest) {
        return nameIn(host, pathPrefix, image) + "@" + digest;
    }

    /** Without the address, so that no log line gets it by accident. */
    @Override
    public String toString() {
        return "RegistryAddress[hidden]";
    }

    private static String nameIn(String host, String pathPrefix, String image) {
        return host + "/" + (pathPrefix.isEmpty() ? "" : pathPrefix + "/") + image;
    }

    private static boolean isName(String name) {
        return name.length() <= LONGEST_NAME && ToolBlock.isPinned(name + ANY_DIGEST);
    }

    /** Java reads no host from a name whose last part begins with a digit, unless the whole is an IP address. */
    private static boolean canBeCalled(String host) {
        URI address = URI.create("https://" + host);
        return address.getHost() != null && address.getPort() != 0 && address.getPort() <= HIGHEST_PORT;
    }
}
