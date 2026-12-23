package dev.codespire.objectstore;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Asks for the addresses of a name. A test gives its own, to show what happens when the answer changes. */
@FunctionalInterface
public interface HostLookup {

    /** The lookup of this machine. */
    HostLookup SYSTEM = InetAddress::getAllByName;

    InetAddress[] lookup(String host) throws UnknownHostException;
}
