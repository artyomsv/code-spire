package dev.codespire.publisher;

import dev.codespire.secrets.NetworkAddresses;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Where a signed link may lead, by the same rules that a store's address has when an administrator saves it.
 *
 * <p>{@code http://} sends the link as plain text, so it may go to a private address only. The connection is then made to
 * the very address that was checked, and never through a proxy: a second lookup, here or at a proxy, could give another
 * answer. {@code https://} keeps the name, which the store's certificate proves, and connects to a checked address too
 * ({@link CheckedAddresses}). Or it goes through the deployment's proxy, which often is the only way out and the only one
 * that can look the name up.
 *
 * <p>A container that can look up no name gets a checked address from the run worker. It is checked here again. An
 * {@code http://} link then goes through the proxy too, when there is one, but only as a tunnel to that address
 * ({@link ConnectRelay}): the proxy looks nothing up, and the request that it logs has no link. The tunnel carries the
 * signed request as plain text, so the proxy could read it.
 */
final class StoreRoute {

    private static final int HTTP_PORT = 80;

    /** What a lookup of a name gives. */
    @FunctionalInterface
    interface HostLookup {
        InetAddress[] lookup(String host) throws UnknownHostException;
    }

    /**
     * @param target     what is connected to
     * @param hostHeader the name that the link was signed for, when the target is an address; null to leave it to the client
     * @param relay      what the target leads through, or null
     */
    record Hop(URI target, String hostHeader, ConnectRelay relay) {
        /** Whether no proxy may be asked. */
        boolean isDirect() {
            return hostHeader != null;
        }

        /** After the last request. */
        void end() {
            if (relay != null) {
                relay.close();
            }
        }
    }

    /** Who says at which address the store is. */
    private enum AddressSource {
        PROCESS_NAMES,
        /** Then this container can look up no name, and an {@code http} link may go through a proxy. */
        RUN_WORKER
    }

    private final HostLookup names;

    private final ProxySelector proxies;

    private final AddressSource source;

    StoreRoute(HostLookup names, ProxySelector proxies) {
        this(names, proxies, AddressSource.PROCESS_NAMES);
    }

    private StoreRoute(HostLookup names, ProxySelector proxies, AddressSource source) {
        this.names = names;
        this.proxies = proxies;
        this.source = source;
    }

    /** The names and the proxy of this process ({@link CorporateTransport}). */
    static StoreRoute ofThisProcess() {
        return new StoreRoute(InetAddress::getAllByName, ProxySelector.getDefault());
    }

    /** The address that the environment gives, or the names of this process when it gives none. */
    static StoreRoute of(Map<String, String> env) throws StoreUnavailableException {
        String given = env.get(StoreSettings.ADDRESS);
        if (given == null || given.isBlank()) {
            return ofThisProcess();
        }
        InetAddress address;
        try {
            address = InetAddress.ofLiteral(given.strip());
        } catch (IllegalArgumentException notAnAddress) {
            throw new StoreUnavailableException(StoreUnavailableException.ADDRESS_REFUSED);
        }
        return new StoreRoute(host -> new InetAddress[] {address}, ProxySelector.getDefault(), AddressSource.RUN_WORKER);
    }

    Hop to(URI link) throws StoreUnavailableException {
        return "http".equalsIgnoreCase(link.getScheme()) ? plain(link) : encrypted(link);
    }

    private Hop plain(URI link) throws StoreUnavailableException {
        InetAddress[] found = addressesOf(link);
        for (InetAddress address : found) {
            if (!NetworkAddresses.isPrivate(address)) { // Loopback and link-local are not private either.
                throw new StoreUnavailableException(StoreUnavailableException.ADDRESS_REFUSED);
            }
        }
        String port = link.getPort() < 0 ? "" : ":" + link.getPort();
        Optional<InetSocketAddress> proxy = source == AddressSource.RUN_WORKER ? proxyFor(link) : Optional.empty();
        if (proxy.isEmpty()) {
            return new Hop(at(link, literal(found[0]) + port), link.getHost() + port, null);
        }
        String store = literal(found[0]) + (port.isEmpty() ? ":" + HTTP_PORT : port);
        ConnectRelay relay = ConnectRelay.to(store, proxy.orElseThrow());
        return new Hop(at(link, relay.authority()), link.getHost() + port, relay);
    }

    private Hop encrypted(URI link) throws StoreUnavailableException {
        InetAddress[] found;
        try {
            found = addressesOf(link);
        } catch (StoreUnavailableException unknownHere) {
            if (proxyFor(link).isEmpty()) {
                throw unknownHere;
            }
            found = new InetAddress[0];
        }
        for (InetAddress address : found) {
            if (NetworkAddresses.isForbidden(address)) {
                throw new StoreUnavailableException(StoreUnavailableException.ADDRESS_REFUSED);
            }
        }
        if (found.length > 0) {
            CheckedAddresses.keep(link.getHost(), found); // The client looks the name up again when it connects.
        }
        return new Hop(link, null, null);
    }

    private Optional<InetSocketAddress> proxyFor(URI link) {
        List<Proxy> chosen = proxies == null ? List.of() : proxies.select(link);
        return chosen == null ? Optional.empty() : chosen.stream().filter(proxy -> proxy.type() != Proxy.Type.DIRECT)
                .map(Proxy::address).filter(InetSocketAddress.class::isInstance).map(InetSocketAddress.class::cast)
                .findFirst();
    }

    private InetAddress[] addressesOf(URI link) throws StoreUnavailableException {
        try {
            InetAddress[] found = names.lookup(link.getHost());
            if (found != null && found.length > 0) {
                return found;
            }
        } catch (UnknownHostException unknown) {
            // Not passed on: the text names the host of the store.
        }
        throw new StoreUnavailableException(StoreUnavailableException.UNREACHABLE);
    }

    /** The path and the query stay as they were signed. */
    private static URI at(URI link, String authority) {
        String path = link.getRawPath() == null ? "" : link.getRawPath();
        String query = link.getRawQuery() == null ? "" : "?" + link.getRawQuery();
        return URI.create("http://" + authority + path + query);
    }

    private static String literal(InetAddress address) {
        String text = address.getHostAddress();
        return text.contains(":") ? "[" + text + "]" : text;
    }
}
