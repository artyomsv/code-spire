package dev.codespire.objectstore;

import dev.codespire.secrets.NetworkAddresses;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;

/**
 * An early answer for the person who types an address that no call would accept. It looks at the host that is really called,
 * so the bucket's name is in front when the path style is off. It is not the protection: that is
 * {@link AddressGuard}, at each connect. So a name that cannot be looked up now passes here.
 */
public final class StoreAddressCheck {

    private final HostLookup lookup;

    private final Duration limit;

    public StoreAddressCheck(HostLookup lookup) {
        this(lookup, S3Clients.CALL_LIMIT);
    }

    /** @param limit how long {@link #addressFor} may wait for the lookup */
    StoreAddressCheck(HostLookup lookup, Duration limit) {
        this.lookup = lookup;
        this.limit = limit;
    }

    /** @throws InvalidStoreException when the address leads to a place that no call would accept */
    public void requireAllowed(StoreLocation location) {
        InetAddress[] found;
        try {
            found = lookup.lookup(CalledHost.of(location));
        } catch (UnknownHostException e) {
            return;
        }
        for (InetAddress address : found) {
            if (NetworkAddresses.isForbidden(address)) {
                throw new InvalidStoreException("The address leads to a loopback, link-local or unspecified address, which"
                        + " is not allowed. Use the address of the store in your network.");
            }
            if (location.isPlainHttp() && !NetworkAddresses.isPrivate(address)) {
                throw new InvalidStoreException("Use https:// for this address. http:// is allowed only for a private"
                        + " address.");
            }
        }
    }

    /**
     * An address of the store that a signed link leads to, by the rules of every other call. It is for a container that
     * can look up no name: it gets this one checked address. It takes no longer than a call to the store may.
     *
     * @return an IPv4 address when there is one, and nothing else for {@code http://}
     * @throws ObjectStoreException when the name has no address that may be called; it names neither
     */
    public InetAddress addressFor(URI link) {
        boolean isPlain = "http".equalsIgnoreCase(link.getScheme());
        InetAddress[] allowed;
        try {
            allowed = new AddressGuard(isPlain, new LimitedLookup(lookup, limit)).resolve(link.getHost());
        } catch (ForbiddenAddressException refused) {
            throw new ObjectStoreException(StoreFault.ADDRESS_REFUSED);
        } catch (UnknownHostException unknown) {
            throw new ObjectStoreException(StoreFault.UNREACHABLE);
        }
        for (InetAddress address : allowed) {
            if (address instanceof Inet4Address) {
                return address;
            }
        }
        if (isPlain) {
            throw new ObjectStoreException(StoreFault.ADDRESS_REFUSED);
        }
        return allowed[0];
    }
}
