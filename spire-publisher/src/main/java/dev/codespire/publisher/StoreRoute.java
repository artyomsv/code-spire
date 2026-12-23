package dev.codespire.publisher;

import dev.codespire.secrets.NetworkAddresses;

import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;

/**
 * Where a signed link may lead, by the same rules that a store's address has when an administrator saves it.
 *
 * <p>{@code http://} sends the link as plain text, so it may go to a private address only. The connection is then made to
 * the very address that was checked, and never through a proxy: a second lookup, here or at a proxy, could give another
 * answer. {@code https://} keeps the name, which the store's certificate proves, and connects to a checked address too
 * ({@link CheckedAddresses}). Or it goes through the deployment's proxy, which often is the only way out and the only one
 * that can look the name up.
 */
final class StoreRoute {

    /** What a lookup of a name gives. */
    @FunctionalInterface
    interface HostLookup {
        InetAddress[] lookup(String host) throws UnknownHostException;
    }

    /**
     * @param target     what is connected to
     * @param hostHeader the name that the link was signed for, when the target is an address; null to leave it to the client
     */
    record Hop(URI target, String hostHeader) {
        /** Whether no proxy may be asked. */
        boolean isDirect() {
            return hostHeader != null;
        }
    }

    private final HostLookup names;

    private final ProxySelector proxies;

    StoreRoute(HostLookup names, ProxySelector proxies) {
        this.names = names;
        this.proxies = proxies;
    }

    /** The names and the proxy of this process ({@link CorporateTransport}). */
    static StoreRoute ofThisProcess() {
        return new StoreRoute(InetAddress::getAllByName, ProxySelector.getDefault());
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
        return new Hop(at(link, literal(found[0]) + port), link.getHost() + port);
    }

    private Hop encrypted(URI link) throws StoreUnavailableException {
        InetAddress[] found;
        try {
            found = addressesOf(link);
        } catch (StoreUnavailableException unknownHere) {
            if (!isProxied(link)) {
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
        return new Hop(link, null);
    }

    private boolean isProxied(URI link) {
        List<Proxy> chosen = proxies == null ? List.of() : proxies.select(link);
        return chosen != null && chosen.stream().anyMatch(proxy -> proxy.type() != Proxy.Type.DIRECT);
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
