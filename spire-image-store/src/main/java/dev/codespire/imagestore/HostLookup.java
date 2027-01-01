package dev.codespire.imagestore;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Asks for the addresses of a name. A test gives its own, because its servers have names that nobody knows. */
@FunctionalInterface
interface HostLookup {

    /** The lookup of this machine. */
    HostLookup SYSTEM = InetAddress::getAllByName;

    InetAddress[] lookup(String host) throws UnknownHostException;
}
