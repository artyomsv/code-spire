package dev.codespire.publisher;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Keeps the answer that was checked for a name. The HTTP client looks the name of an {@code https} link up again when it
 * connects, which can be many minutes later, and a second answer could be an address that must not be called. The link
 * keeps its name, because the certificate is checked against it.
 *
 * <p>Java loads this as the resolver of the whole process ({@code META-INF/services}). A name that nobody kept is looked
 * up as before. Java's own cache cannot do this: it forgets after seconds, and its setting is read only once, at a first
 * lookup that can come earlier than ours.
 */
public final class CheckedAddresses extends InetAddressResolverProvider {

    private static final Map<String, List<InetAddress>> KEPT = new ConcurrentHashMap<>();

    /**
     * From now on this process gets only these addresses for the name. Each one is kept with the name: for an address
     * without one the HTTP client checks the certificate against the address, and asks the store for no name.
     */
    static void keep(String host, InetAddress... checked) {
        KEPT.put(keyOf(host), Stream.of(checked).map(address -> named(host, address)).toList());
    }

    private static InetAddress named(String host, InetAddress address) {
        try {
            return InetAddress.getByAddress(host, address.getAddress());
        } catch (UnknownHostException impossible) {
            throw new IllegalStateException("an address of a wrong length", impossible);
        }
    }

    @Override
    public String name() {
        return "spire-checked-addresses";
    }

    @Override
    public InetAddressResolver get(Configuration configuration) {
        return before(configuration.builtinResolver());
    }

    /** Asks the system only for a name that was not kept. */
    static InetAddressResolver before(InetAddressResolver system) {
        return new Resolver(system);
    }

    private static String keyOf(String host) {
        return host.toLowerCase(Locale.ROOT);
    }

    private record Resolver(InetAddressResolver system) implements InetAddressResolver {

        @Override
        public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
            List<InetAddress> kept = KEPT.get(keyOf(host));
            return kept == null ? system.lookupByName(host, policy) : kept.stream();
        }

        @Override
        public String lookupByAddress(byte[] address) throws UnknownHostException {
            return system.lookupByAddress(address);
        }
    }
}
