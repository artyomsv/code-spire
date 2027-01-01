package dev.codespire.contract.image;

import java.util.Objects;
import java.util.UUID;

/**
 * How to reach one image registry, with its login. It travels only encrypted, as a {@link SealedImageRegistry}.
 *
 * @param revision   counts the saves of this registry: a higher one is newer
 * @param host       with its port when it has one, and without a scheme: a registry is called over HTTPS only
 * @param pathPrefix empty when images are at the top
 */
public record ImageRegistryConnection(UUID id, long revision, String host, String pathPrefix, String username,
                                      String secret) {

    public ImageRegistryConnection {
        Objects.requireNonNull(id, "id");
        if (revision < 1) {
            throw new IllegalArgumentException("an image registry's revision starts at 1");
        }
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(pathPrefix, "pathPrefix");
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(secret, "secret");
    }

    /** Names no login and no address: a record prints every component, and this one reaches log lines and exceptions. */
    @Override
    public String toString() {
        return "ImageRegistryConnection[id=" + id + ", revision=" + revision + "]";
    }
}
