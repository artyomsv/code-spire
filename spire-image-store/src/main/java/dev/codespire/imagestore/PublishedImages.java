package dev.codespire.imagestore;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The registries of the published parts, read without a login. The token of a stranger is kept for each repository. */
final class PublishedImages implements PublishedParts {

    private final RegistryClient client;

    private final Map<String, RegistryRepository> repositories = new ConcurrentHashMap<>();

    PublishedImages(RegistryClient client) {
        this.client = client;
    }

    @Override
    public byte[] manifest(ImageName part, String digest) {
        return repository(part.host(), part.repository()).manifest(digest);
    }

    @Override
    public byte[] config(ImageName part, String digest) {
        return repository(part.host(), part.repository()).config(digest);
    }

    /** @return false when the layer must be opened again ({@link RegistryRepository#upload}) */
    boolean copy(Layer layer, RegistryRepository target) {
        return repository(layer.host(), layer.repository()).layer(layer.digest(), content ->
                target.upload(layer.digest(), layer.size(),
                        out -> Digests.copy(content, layer.digest(), layer.size(), out)));
    }

    /** @param out its own failures come out of here as they are, and are no fault of a registry */
    void write(Layer layer, OutputStream out) throws IOException {
        IOException failed = repository(layer.host(), layer.repository()).layer(layer.digest(), content -> {
            try {
                Digests.copy(content, layer.digest(), layer.size(), out);
                return null;
            } catch (IOException e) {
                return e;
            }
        });
        if (failed != null) {
            throw failed;
        }
    }

    private RegistryRepository repository(String host, String repository) {
        return repositories.computeIfAbsent(host + "/" + repository,
                name -> RegistryRepository.published(client, host, repository));
    }
}
