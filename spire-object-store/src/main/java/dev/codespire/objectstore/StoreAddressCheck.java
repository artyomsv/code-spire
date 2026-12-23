package dev.codespire.objectstore;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * An early answer for the person who types an address that no call would accept. It is not the protection: that is
 * {@link AddressGuard}, at each connect. So a name that cannot be looked up now passes here.
 */
public final class StoreAddressCheck {

    private final HostLookup lookup;

    public StoreAddressCheck(HostLookup lookup) {
        this.lookup = lookup;
    }

    /** @throws InvalidStoreException when the address leads to a place that no call would accept */
    public void requireAllowed(StoreLocation location) {
        InetAddress[] found;
        try {
            found = lookup.lookup(URI.create(location.endpoint()).getHost());
        } catch (UnknownHostException e) {
            return;
        }
        for (InetAddress address : found) {
            if (NetworkAddresses.isForbidden(address)) {
                throw new InvalidStoreException("The address leads to this machine or to a link-local address. Use the"
                        + " address of the store in your network.");
            }
            if (location.isPlainHttp() && !NetworkAddresses.isPrivate(address)) {
                throw new InvalidStoreException("Use https:// for this address. http:// is allowed only for a private"
                        + " address.");
            }
        }
    }
}
