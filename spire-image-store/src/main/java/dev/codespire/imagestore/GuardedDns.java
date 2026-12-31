package dev.codespire.imagestore;

import dev.codespire.secrets.NetworkAddresses;
import org.apache.hc.client5.http.DnsResolver;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The name lookup of the HTTP client. It returns the very addresses that it checked, and the client connects to those. A
 * check before the call alone could be tricked by a name whose answer changes between the check and the connect.
 *
 * <p>One forbidden address refuses the name, also when others are fine: the client tries them one after the other.
 *
 * @param limit how long one lookup may take. The lookup of the machine has no limit, so each one has a thread of its own
 */
record GuardedDns(HostLookup lookup, Duration limit) implements DnsResolver {

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] found = limitedLookup(host);
        if (found == null || found.length == 0) {
            throw new UnknownHostException("the name has no address");
        }
        for (InetAddress address : new InetAddress[] {found[0]}) {
            if (NetworkAddresses.isForbidden(address)) {
                throw new ForbiddenAddressException();
            }
        }
        return found;
    }

    @Override
    public String resolveCanonicalHostname(String host) {
        return host;
    }

    private InetAddress[] limitedLookup(String host) throws UnknownHostException {
        FutureTask<InetAddress[]> answer = new FutureTask<>(() -> lookup.lookup(host));
        Thread.ofPlatform().daemon().name("registry-name-lookup").start(answer);
        try {
            return answer.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException late) {
            answer.cancel(true);
            throw new UnknownHostException("the lookup took too long");
        } catch (InterruptedException stopping) {
            answer.cancel(true);
            Thread.currentThread().interrupt();
            throw new UnknownHostException("the lookup was interrupted");
        } catch (ExecutionException failed) {
            throw new UnknownHostException("the lookup failed");
        }
    }

    /** A name leads to an address that must not be called. The type is what the client's resolver may throw. */
    static final class ForbiddenAddressException extends UnknownHostException {

        private static final long serialVersionUID = 1L;

        ForbiddenAddressException() {
            super("the name leads to an address that must not be called");
        }
    }
}
