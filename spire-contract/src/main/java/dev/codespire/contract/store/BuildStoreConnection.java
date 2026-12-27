package dev.codespire.contract.store;

import java.util.Objects;
import java.util.UUID;

/**
 * How to reach one build store, with its keys. It travels only encrypted, as a {@link SealedBuildStore}.
 *
 * @param revision  counts the saves of this store: a higher one is newer
 * @param region    empty when the server has none
 * @param pathStyle whether the bucket is a part of the path, and not of the host name
 */
public record BuildStoreConnection(UUID id, long revision, String endpoint, String region, String bucket,
                                   String pathPrefix, boolean pathStyle, String accessKey, String secretKey) {

    public BuildStoreConnection {
        Objects.requireNonNull(id, "id");
        if (revision < 1) {
            throw new IllegalArgumentException("a build store's revision starts at 1");
        }
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(bucket, "bucket");
        Objects.requireNonNull(pathPrefix, "pathPrefix");
        Objects.requireNonNull(accessKey, "accessKey");
        Objects.requireNonNull(secretKey, "secretKey");
    }

    /** Names no key and no address: a record prints every component, and this one reaches log lines and exceptions. */
    @Override
    public String toString() {
        return "BuildStoreConnection[id=" + id + ", revision=" + revision + "]";
    }
}
