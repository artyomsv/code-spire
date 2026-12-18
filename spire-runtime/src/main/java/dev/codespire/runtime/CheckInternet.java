package dev.codespire.runtime;

import java.util.Objects;

/**
 * What the check commands of a verify may reach. The checks run code the agent wrote, so the repository's internet
 * setting for that agent governs them too.
 *
 * <p>{@link Kind#AS_INSTALLED} is a repository with no setting: each runtime keeps what it did before the setting
 * reached the checks. {@link Kind#CLOSED} is no network. {@link Kind#PROXIED} is one proxy that filters by host name,
 * made for the attempt: {@code proxy} says what it lets through.
 *
 * @param proxy what the attempt's proxy lets through; set for {@link Kind#PROXIED} and only there
 */
public record CheckInternet(Kind kind, EgressPolicy proxy) {

    public enum Kind { AS_INSTALLED, CLOSED, PROXIED }

    public static final CheckInternet AS_INSTALLED = new CheckInternet(Kind.AS_INSTALLED, null);
    public static final CheckInternet CLOSED = new CheckInternet(Kind.CLOSED, null);

    public CheckInternet {
        Objects.requireNonNull(kind, "kind");
        if ((kind == Kind.PROXIED) != (proxy != null)) {
            throw new IllegalArgumentException("checks have a proxy policy when they are proxied, and only then");
        }
        if (proxy != null && !proxy.proxiesTheAgent() && kind == Kind.CLOSED) {
            throw new IllegalArgumentException("the proxy of proxied checks is never OFF");
        }
    }

    /** Through a proxy that lets {@code proxy} through. */
    public static CheckInternet through(EgressPolicy proxy) {
        return new CheckInternet(Kind.PROXIED, Objects.requireNonNull(proxy, "proxy"));
    }

    /** Whether the checks reach the network through a proxy of their own. */
    public boolean throughAProxy() {
        return kind == Kind.PROXIED;
    }
}
