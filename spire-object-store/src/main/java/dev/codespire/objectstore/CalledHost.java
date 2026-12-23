package dev.codespire.objectstore;

import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.time.Duration;

/**
 * The host that a call to a store really goes to. Without the path style that is the bucket's name in front of the
 * address, but not for an IP address, and not for every name of a bucket. So this asks the client library, which signs a
 * link without sending anything, and does not repeat its rules.
 */
public final class CalledHost {

    /** Signs a link that nobody gets. */
    private static final StoreKeys NO_KEYS = new StoreKeys("none", "none");

    private CalledHost() {
    }

    public static String of(StoreLocation location) {
        try (S3Presigner signer = S3Clients.signer(new StoreConnection(location, NO_KEYS))) {
            return URI.create(signer.presignGetObject(link -> link.signatureDuration(Duration.ofMinutes(1))
                    .getObjectRequest(get -> get.bucket(location.bucket()).key("none"))).url().toString()).getHost();
        }
    }
}
