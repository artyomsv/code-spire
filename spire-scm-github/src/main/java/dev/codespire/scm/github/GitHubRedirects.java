package dev.codespire.scm.github;

import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpResponse;

/**
 * Trust the configured host. For other hosts reject unspecified, loopback, link-local,
 * site-local (IPv4 private or IPv6 fec0::/10) and IPv6 unique-local (fc00::/7) addresses.
 */
record GitHubRedirects(URI baseUri, String method, String path, Resolver resolver) {
    interface Resolver {
        InetAddress[] lookup(String host) throws UnknownHostException;
    }

    GitHubRedirects(URI baseUri, String method, String path) {
        this(baseUri, method, path, InetAddress::getAllByName);
    }

    URI resolveLocation(URI current, HttpResponse<?> response) {
        int status = response.statusCode();
        String location = response.headers().firstValue("Location")
                .orElseThrow(() -> new GitHubApiException(status, method, path));
        return resolve(current, location, status);
    }

    // Never echo an attacker-controlled Location in an error.
    private URI resolve(URI current, String location, int status) {
        try {
            return current.resolve(location);
        } catch (IllegalArgumentException e) {
            throw new GitHubApiException(status, method, path, "unparseable redirect target refused");
        }
    }

    void requireSafeRedirectTarget(URI target, int status) {
        String host = target.getHost();
        if (host == null) {
            throw new GitHubApiException(status, method, path, "redirect without a host refused");
        }
        if (host.equalsIgnoreCase(baseUri.getHost())) {
            return;
        }
        try {
            for (InetAddress address : resolver.lookup(host)) {
                if (isPrivateAddress(address)) {
                    throw new GitHubApiException(status, method, path,
                            "redirect to non-public address refused: " + host);
                }
            }
        } catch (UnknownHostException e) {
            throw new UncheckedIOException("GitHub API " + method + " " + path
                    + " redirect target did not resolve", e);
        }
    }

    private static boolean isPrivateAddress(InetAddress address) {
        if (address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isAnyLocalAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        return raw.length == 16 && (raw[0] & 0xFE) == 0xFC; // IPv6 unique-local fc00::/7
    }
}
