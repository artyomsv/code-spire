package dev.codespire.objectstore;

import dev.codespire.secrets.NetworkAddresses;
import org.apache.hc.client5.http.DnsResolver;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * The name lookup of the HTTP client. It returns the very addresses that it checked, and the client connects to those. A
 * check before the call alone could be tricked by a name whose answer changes between the check and the connect.
 *
 * <p>One forbidden address refuses the name, also when others are fine: the client tries them one after the other.
 *
 * @param privateOnly for {@code http://}: refuse every address that is not private
 */
record AddressGuard(boolean privateOnly, HostLookup lookup) implements DnsResolver {

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] found = lookup.lookup(host);
        if (found == null || found.length == 0) {
            throw new UnknownHostException("the name has no address");
        }
        for (InetAddress address : found) {
            if (NetworkAddresses.isForbidden(address) || (privateOnly && !NetworkAddresses.isPrivate(address))) {
                throw new ForbiddenAddressException();
            }
        }
        return found;
    }

    @Override
    public String resolveCanonicalHostname(String host) {
        return host;
    }
}
