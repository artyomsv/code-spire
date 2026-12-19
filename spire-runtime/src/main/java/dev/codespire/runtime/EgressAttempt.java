package dev.codespire.runtime;

import java.util.Objects;

/**
 * One host a unit asked one of its proxies for, whether the proxy let it through, and whether a connection was made.
 *
 * <p>Hosts and ports only. The proxy log it is read from is agent-controlled text, so nothing else from it leaves
 * the arm, and a corporate upstream's credentials never appear here.
 *
 * @param unreached the proxy let it through and no connection was seen: the network stopped it, the name does not
 *                  resolve, or nothing answered
 */
public record EgressAttempt(String host, int port, boolean allowed, boolean unreached, Source source) {

    /** MODEL: on the way to the harness's own hosts. WEB: what the agent opened under the repository's setting. */
    public enum Source { MODEL, WEB }

    /** A request on the model's way that was refused, or made its connection. */
    public EgressAttempt(String host, int port, boolean allowed) {
        this(host, port, allowed, false, Source.MODEL);
    }

    public EgressAttempt {
        if (host == null || host.isBlank()) throw new IllegalArgumentException("an egress attempt names its host");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("not a port: " + port);
        Objects.requireNonNull(source, "source");
    }

    /** The same request, seen by another of the unit's proxies. */
    public EgressAttempt from(Source proxy) {
        return new EgressAttempt(host, port, allowed, unreached, proxy);
    }
}
