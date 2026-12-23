package dev.codespire.objectstore;

import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.net.SocketException;

/** Where a test's own server is reached: a store may never be on loopback, and there is no switch that allows it. */
public final class TestAddresses {

    private TestAddresses() {
    }

    /** A private IPv4 address of this machine. A server that listens on every address answers there. */
    public static String ofThisMachine() {
        try {
            return NetworkInterface.networkInterfaces()
                    .flatMap(NetworkInterface::inetAddresses)
                    .filter(Inet4Address.class::isInstance)
                    .filter(address -> address.isSiteLocalAddress())
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("this machine has no private IPv4 address"))
                    .getHostAddress();
        } catch (SocketException e) {
            throw new IllegalStateException("cannot read the network interfaces", e);
        }
    }
}
