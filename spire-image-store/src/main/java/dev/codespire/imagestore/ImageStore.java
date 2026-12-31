package dev.codespire.imagestore;

import dev.codespire.contract.work.CheckImage;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Makes the image of a check from its published parts and keeps it where a container runtime can take it. No build and no
 * container runs for it, and no file is written.
 *
 * <p>Every failure is an {@link ImageStoreException} with a named fault.
 */
public final class ImageStore implements AutoCloseable {

    private static final String IMAGE = "spire-check";

    private final RegistryClient client;

    private final PublishedImages published;

    private final ImageComposer composer;

    public ImageStore() {
        this(new RegistryClient());
    }

    ImageStore(RegistryClient client) {
        this.client = client;
        this.published = new PublishedImages(client);
        this.composer = new ImageComposer(published);
    }

    /** Reads the documents of the base and the tools, without a login. An image that was made before is not read again. */
    public ComposedImage compose(CheckImage image) {
        return composer.compose(image);
    }

    /**
     * Copies the image into a registry when it is not there. It is asked for by its own digest, so nobody can put another
     * image in its place.
     *
     * @param mayContinue asked before each layer and each document. False ends the copy as {@code STOPPED}; what is
     *                    already copied stays, and the next try goes on from there
     * @return the name to run it by, with its digest
     */
    public String save(ComposedImage image, RegistryLogin login, BooleanSupplier mayContinue) {
        RegistryRepository target = RegistryRepository.own(client, login, IMAGE, RegistryRepository.PULL_AND_PUSH);
        String name = login.address().reference(IMAGE, image.digest());
        requireMore(mayContinue);
        if (target.hasManifest(image.digest())) {
            return name;
        }
        copyLayers(image, target, mayContinue);
        for (Platform platform : image.platforms()) {
            requireMore(mayContinue);
            byte[] config = platform.config();
            if (!target.hasBlob(Digests.of(config))) {
                target.upload(config);
            }
        }
        for (Platform platform : image.platforms()) {
            requireMore(mayContinue);
            byte[] manifest = platform.manifest();
            target.putManifest(Digests.of(manifest), MediaTypes.MANIFEST, manifest);
        }
        requireMore(mayContinue);
        target.putManifest(image.digest(), MediaTypes.INDEX, image.index());
        // No question here: with the index in place the next save finds the image and would never set the tag.
        target.putManifest(image.tag(), MediaTypes.INDEX, image.index());
        return name;
    }

    private void copyLayers(ComposedImage image, RegistryRepository target, BooleanSupplier mayContinue) {
        Set<String> seen = new HashSet<>();
        for (Platform platform : image.platforms()) {
            for (Layer layer : platform.layers()) {
                if (!seen.add(layer.digest())) {
                    continue;
                }
                requireMore(mayContinue);
                if (!target.hasBlob(layer.digest())) {
                    RegistryRepository.twice(() -> published.copy(layer, target));
                }
            }
        }
    }

    /**
     * Writes the image for {@code docker load}, named {@code spire-check:<tag>}. A layer that fails its check leaves a tar
     * that is cut off, which no daemon loads.
     *
     * @throws UncheckedIOException when {@code out} fails
     */
    public void writeArchive(ComposedImage image, String os, String arch, OutputStream out) {
        Platform platform = image.platforms().stream()
                .filter(each -> each.os().equals(os) && each.arch().equals(arch))
                .findFirst()
                .orElseThrow(() -> new ImageStoreException(ImageStoreFault.BLOCK_MISSING));
        try {
            new ImageArchive(published).write(IMAGE, image.tag(), platform, out);
        } catch (IOException e) {
            throw new UncheckedIOException("The archive cannot be written", e);
        }
    }

    /** Saves a tiny image, reads it back, and deletes it when the registry allows that. */
    public void test(RegistryLogin login) {
        new RegistryProbe(RegistryRepository.own(client, login, RegistryProbe.IMAGE, RegistryRepository.EVERYTHING)).run();
    }

    private static void requireMore(BooleanSupplier mayContinue) {
        if (Thread.currentThread().isInterrupted() || !mayContinue.getAsBoolean()) {
            throw new ImageStoreException(ImageStoreFault.STOPPED);
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
