package dev.codespire.secrets;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Optional;

/**
 * Which addresses a store may have. Loopback, link-local and unspecified addresses are never a store: they reach what
 * listens only for this machine, or its cloud's metadata service. Another address of this machine is not refused. An IPv6
 * address that holds an IPv4 one is judged by the IPv4 one.
 *
 * <p>It is here, and not beside the client of the store, because the publisher calls a store too and must not inherit that
 * client: one rule for both, with the JDK alone.
 */
public final class NetworkAddresses {

    private static final int IPV4_LENGTH = 4;

    private static final int IPV4_OFFSET = 12;

    /** {@code ::ffff:0:0/96}, {@code ::/96} and {@code 64:ff9b::/96}: mapped, compatible and NAT64. */
    private static final byte[][] PREFIXES_WITH_IPV4 = {
            {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF},
            {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
            {0, 0x64, (byte) 0xFF, (byte) 0x9B, 0, 0, 0, 0, 0, 0, 0, 0},
    };

    private NetworkAddresses() {
    }

    /** Loopback, link-local or unspecified. */
    public static boolean isForbidden(InetAddress address) {
        return isThisMachineOrLinkLocal(address)
                || embeddedIpv4(address).filter(NetworkAddresses::isThisMachineOrLinkLocal).isPresent();
    }

    /** RFC 1918, or an IPv6 unique local address ({@code fc00::/7}). */
    public static boolean isPrivate(InetAddress address) {
        InetAddress judged = embeddedIpv4(address).orElse(address);
        if (judged instanceof Inet4Address) {
            return judged.isSiteLocalAddress();
        }
        return (judged.getAddress()[0] & 0xFE) == 0xFC;
    }

    private static boolean isThisMachineOrLinkLocal(InetAddress address) {
        return address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isAnyLocalAddress();
    }

    private static Optional<InetAddress> embeddedIpv4(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (!(address instanceof Inet6Address)) {
            return Optional.empty();
        }
        boolean holdsIpv4 = Arrays.stream(PREFIXES_WITH_IPV4)
                .anyMatch(prefix -> Arrays.equals(bytes, 0, IPV4_OFFSET, prefix, 0, IPV4_OFFSET));
        return holdsIpv4 ? Optional.of(ipv4(bytes)) : Optional.empty();
    }

    private static InetAddress ipv4(byte[] ipv6) {
        try {
            return InetAddress.getByAddress(Arrays.copyOfRange(ipv6, IPV4_OFFSET, IPV4_OFFSET + IPV4_LENGTH));
        } catch (UnknownHostException e) {
            throw new IllegalStateException("four bytes are always an IPv4 address", e);
        }
    }
}
