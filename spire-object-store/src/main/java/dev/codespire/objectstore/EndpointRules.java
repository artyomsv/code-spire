package dev.codespire.objectstore;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

/** The rules and the normal form of a store's address. */
final class EndpointRules {

    private static final int MAX_LENGTH = 300;

    private static final int MAX_PORT = 65_535;

    private static final int HTTPS_PORT = 443;

    private static final int HTTP_PORT = 80;

    private static final Pattern HOST = Pattern.compile("[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?");

    /** Segments of plain characters: no percent sign, so nothing is decoded later to something else. */
    private static final Pattern PATH = Pattern.compile("(/[A-Za-z0-9_-][A-Za-z0-9._-]*)*");

    private EndpointRules() {
    }

    static String normal(String typed) {
        URI address = parsed(typed);
        String scheme = scheme(address);
        requireNoExtras(address);
        String host = host(address);
        String path = path(address);
        return scheme + "://" + host + port(address, scheme) + path;
    }

    private static URI parsed(String typed) {
        String given = typed == null ? "" : typed.strip();
        if (given.isEmpty()) {
            throw new InvalidStoreException("The address is empty.");
        }
        if (given.length() > MAX_LENGTH) {
            throw new InvalidStoreException("The address is longer than " + MAX_LENGTH + " characters.");
        }
        try {
            return new URI(given);
        } catch (URISyntaxException e) {
            // Without the cause: it repeats the address, and an address can hold a password.
            throw new InvalidStoreException("The address is not valid. Example: https://s3.example.com");
        }
    }

    private static String scheme(URI address) {
        String scheme = address.getScheme() == null ? "" : address.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) {
            throw new InvalidStoreException("The address must start with https://");
        }
        return scheme;
    }

    private static void requireNoExtras(URI address) {
        String authority = address.getRawAuthority();
        if (address.getRawUserInfo() != null || (authority != null && authority.contains("@"))) {
            throw new InvalidStoreException("The address must not hold a user or a password.");
        }
        if (address.getRawQuery() != null || address.getRawFragment() != null) {
            throw new InvalidStoreException("The address must not have a part after ? or #.");
        }
    }

    private static String host(URI address) {
        String authority = address.getRawAuthority();
        if (authority != null && authority.startsWith("[")) {
            throw new InvalidStoreException("An IPv6 address cannot be used. Use a name or an IPv4 address.");
        }
        String host = address.getHost() == null ? "" : address.getHost().toLowerCase(Locale.ROOT);
        if (!HOST.matcher(host).matches() || host.contains("..")) {
            throw new InvalidStoreException("The address has no valid host name.");
        }
        return host;
    }

    private static String port(URI address, String scheme) {
        int port = address.getPort();
        int standard = scheme.equals("https") ? HTTPS_PORT : HTTP_PORT;
        if (port == -1 || port == standard) {
            return "";
        }
        if (port < 1 || port > MAX_PORT) {
            throw new InvalidStoreException("The port of the address must be from 1 to " + MAX_PORT + ".");
        }
        return ":" + port;
    }

    private static String path(URI address) {
        String path = LocationRules.withoutSlashAtTheEnd(address.getRawPath() == null ? "" : address.getRawPath());
        if (!PATH.matcher(path).matches()) {
            throw new InvalidStoreException("The path of the address has a character that is not allowed.");
        }
        return path;
    }
}
