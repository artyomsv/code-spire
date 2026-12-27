package dev.codespire.runtime;

import java.net.URI;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * The signed link with which a container reads a finished build from its build store, instead of from the build's disk.
 * A container that has one mounts no handoff of that build. A signed link is a secret: neither an exception nor
 * {@link #toString} holds it.
 */
public final class StoreLink {

    /** The link itself. */
    public static final String VARIABLE = "SPIRE_STORE_GET_URL";

    /** An address of the store that the run worker has checked, for a container that can look up no name. */
    public static final String ADDRESS = "SPIRE_STORE_ADDRESS";

    /** Every variable that carries something of a build store starts with this. */
    public static final String PREFIX = "SPIRE_STORE_";

    static final String NOT_USABLE = "the link to the build store is not an http or https address with a host";

    private static final int HTTPS_PORT = 443;

    private static final int HTTP_PORT = 80;

    private final URI link;

    private final String address;

    private StoreLink(URI link, String address) {
        this.link = link;
        this.address = address;
    }

    public static boolean isIn(ContainerSpec container) {
        return container.environment().containsKey(VARIABLE);
    }

    /**
     * The container's link, or empty when it has none.
     *
     * @throws IllegalArgumentException when it is not an http or https address with a host
     */
    public static Optional<StoreLink> of(ContainerSpec container) {
        String text = container.environment().get(VARIABLE);
        return text == null ? Optional.empty()
                : Optional.of(new StoreLink(parsed(text), container.environment().get(ADDRESS)));
    }

    private static URI parsed(String text) {
        URI uri;
        try {
            uri = URI.create(text);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException(NOT_USABLE); // The JDK's message holds the whole link.
        }
        boolean isWeb = uri.getScheme() != null && uri.getScheme().toLowerCase(Locale.ROOT).matches("https?");
        if (!isWeb || uri.getHost() == null) {
            throw new IllegalArgumentException(NOT_USABLE);
        }
        return uri;
    }

    /** Whether the store speaks http, without TLS. */
    public boolean isPlain() {
        return "http".equalsIgnoreCase(link.getScheme());
    }

    public int port() {
        if (link.getPort() != -1) {
            return link.getPort();
        }
        return isPlain() ? HTTP_PORT : HTTPS_PORT;
    }

    /** What a proxy is asked for: the store's name when TLS proves it, and the checked address when nothing does. */
    public String target() {
        return isPlain() ? Objects.requireNonNull(address, "an http build store needs its checked address") : link.getHost();
    }

    /** The address that the run worker checked, or null. */
    public String address() {
        return address;
    }

    @Override
    public String toString() {
        return "StoreLink[redacted]";
    }
}
