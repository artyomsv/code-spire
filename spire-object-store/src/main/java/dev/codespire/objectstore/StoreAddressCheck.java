package dev.codespire.objectstore;

import dev.codespire.secrets.NetworkAddresses;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * An early answer for the person who types an address that no call would accept. It looks at the host that is really called,
 * so the bucket's name is in front when the path style is off. It is not the protection: that is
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
}
