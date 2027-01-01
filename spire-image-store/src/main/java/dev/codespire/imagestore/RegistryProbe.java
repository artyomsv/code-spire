package dev.codespire.imagestore;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

/**
 * Finds out whether a login can save an image and read it back, with an image of a few bytes. It does what a real save
 * does, in the same repository and with the same rights: many registries give rights for each repository, some take an
 * image and no index, and some have rules for tags.
 */
final class RegistryProbe {

    private final RegistryRepository repository;

    private final RegistryRepository removal;

    private final CleanUp cleanUp;

    /** @param removal the same repository, asked for the right to delete too. A login that can save may not have it */
    RegistryProbe(RegistryRepository repository, RegistryRepository removal, CleanUp cleanUp) {
        this.repository = repository;
        this.removal = removal;
        this.cleanUp = cleanUp;
    }

    void run() {
        ProbeImage image = ProbeImage.unique();
        // The newest first: a registry keeps a part that another one names.
        Deque<String> written = new ArrayDeque<>();
        try {
            write(image, written);
            requireKept(image);
        } finally {
            // Before the registry let the login in nothing is there, and each further try with a wrong one can lock an
            // account.
            if (repository.hasLetIn()) {
                cleanUp.start(removal, List.copyOf(written));
            }
        }
    }

    /** A name is noted before its write, because a write that failed here can have reached the registry. */
    private void write(ProbeImage image, Deque<String> written) {
        written.push(blob(image.layer()));
        repository.upload(image.layer());
        written.push(blob(image.config()));
        repository.upload(image.config());
        written.push(manifest(image.manifest()));
        repository.putManifest(Digests.of(image.manifest()), MediaTypes.MANIFEST, image.manifest());
        written.push(manifest(image.index()));
        repository.putManifest(Digests.of(image.index()), MediaTypes.INDEX, image.index());
        written.push("manifests/" + image.tag());
        repository.putManifest(image.tag(), MediaTypes.INDEX, image.index());
    }

    private void requireKept(ProbeImage image) {
        try {
            if (isManifest(image.index()) && isManifest(image.manifest()) && isBlob(image.config())
                    && isBlob(image.layer()) && Arrays.equals(image.index(), repository.manifest(image.tag()))) {
                return;
            }
        } catch (ImageStoreException failed) {
            if (failed.fault() != ImageStoreFault.BLOCK_MISSING && failed.fault() != ImageStoreFault.BLOCK_CHANGED) {
                throw failed;
            }
        }
        throw new ImageStoreException(ImageStoreFault.REFUSED_WRITE);
    }

    private boolean isManifest(byte[] content) {
        return Arrays.equals(content, repository.manifest(Digests.of(content)));
    }

    private boolean isBlob(byte[] content) {
        return Arrays.equals(content, repository.config(Digests.of(content)));
    }

    private static String manifest(byte[] content) {
        return "manifests/" + Digests.of(content);
    }

    private static String blob(byte[] content) {
        return "blobs/" + Digests.of(content);
    }
}
