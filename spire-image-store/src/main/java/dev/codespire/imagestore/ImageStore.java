package dev.codespire.imagestore;

import dev.codespire.contract.work.CheckImage;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Makes the image of a check from its published parts and keeps it where a container runtime can take it. No build and no
 * container runs for it, and no file is written.
 *
 * <p>Every failure is an {@link ImageStoreException} with a named fault.
 */
public final class ImageStore implements AutoCloseable {

    /** The one repository below the address of a registry. */
    static final String IMAGE = "spire-check";

    /**
     * Reads the published parts. It has connections of its own, because a copy holds one of them while it asks for one to
     * the target. From one pool, enough copies within one registry would each hold a connection and wait for another.
     */
    private final RegistryClient sources;

    private final RegistryClient targets;

    private final CleanUp cleanUp = new CleanUp();

    private final PublishedImages published;

    private final ImageComposer composer;

    public ImageStore() {
        this(RegistryClient::new);
    }

    ImageStore(Supplier<RegistryClient> clients) {
        this.sources = clients.get();
        this.targets = clients.get();
        this.published = new PublishedImages(sources);
        this.composer = new ImageComposer(published);
    }

    /** Reads the documents of the base and the tools, without a login. An image that was made before is not read again. */
    public ComposedImage compose(CheckImage image) {
        return composer.compose(image);
    }

    /**
     * Copies the image into a registry when it is not there. It is asked for by its own digest, so nobody can put another
     * image in its place. A clean-up of the registry can take a part of an image and leave the rest, so the parts that it
     * could take are asked for too, and what is missing is written again.
     *
     * @param mayContinue asked before each layer and each document, and during a large layer. False ends the copy as
     *                    {@code STOPPED}; what is already copied stays, and the next try goes on from there
     * @return the name to run it by, with its digest
     */
    public String save(ComposedImage image, RegistryLogin login, BooleanSupplier mayContinue) {
        BooleanSupplier goesOn = () -> !Thread.currentThread().isInterrupted() && mayContinue.getAsBoolean();
        RegistryRepository target = RegistryRepository.own(targets, login, IMAGE, RegistryRepository.PULL_AND_PUSH);
        String name = login.address().reference(IMAGE, image.digest());
        requireMore(goesOn);
        if (!isWhole(image, target, goesOn)) {
            copy(image, target, goesOn);
        }
        // Also for an image that was there: the save that wrote it can have ended before its tag, and somebody can have
        // given the tag to another image.
        if (!target.isTagOf(image.tag(), image.digest())) {
            requireMore(goesOn);
            putTag(image, target);
        }
        return name;
    }

    /**
     * A registry can have tags that nobody may write twice. It refuses the tag when another worker wrote it a moment ago, and
     * also each time when it does not say which image a tag names. So a refused tag that holds these very bytes is no fault.
     */
    private static void putTag(ComposedImage image, RegistryRepository target) {
        try {
            target.putManifest(image.tag(), MediaTypes.INDEX, image.index());
        } catch (ImageStoreException refused) {
            if (refused.fault() != ImageStoreFault.REFUSED_WRITE || !isUnderItsTag(image, target)) {
                throw refused;
            }
        }
    }

    private static boolean isUnderItsTag(ComposedImage image, RegistryRepository target) {
        try {
            return Arrays.equals(image.index(), target.manifest(image.tag()));
        } catch (ImageStoreException unread) {
            return false;
        }
    }

    /** Every part is asked for: a clean-up can take any of them and leave the index, and then no runtime gets the image. */
    private static boolean isWhole(ComposedImage image, RegistryRepository target, BooleanSupplier mayContinue) {
        if (!target.hasManifest(image.digest())) {
            return false;
        }
        for (Platform platform : image.platforms()) {
            requireMore(mayContinue);
            if (!target.hasManifest(Digests.of(platform.manifest())) || !target.hasBlob(Digests.of(platform.config()))) {
                return false;
            }
        }
        for (Layer layer : layersOf(image)) {
            requireMore(mayContinue);
            if (!target.hasBlob(layer.digest())) {
                return false;
            }
        }
        return true;
    }

    private void copy(ComposedImage image, RegistryRepository target, BooleanSupplier mayContinue) {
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
    }

    private void copyLayers(ComposedImage image, RegistryRepository target, BooleanSupplier mayContinue) {
        for (Layer layer : layersOf(image)) {
            requireMore(mayContinue);
            if (!target.hasBlob(layer.digest())) {
                RegistryRepository.twice(() -> published.copy(layer, target, mayContinue));
            }
        }
    }

    /** Each layer once: the platforms of an image can share one. */
    private static Collection<Layer> layersOf(ComposedImage image) {
        Map<String, Layer> layers = new LinkedHashMap<>();
        image.platforms().forEach(platform -> platform.layers()
                .forEach(layer -> layers.putIfAbsent(layer.digest(), layer)));
        return layers.values();
    }

    /**
     * Writes the image for {@code docker load}, named {@link ComposedImage#localName()}. A layer that fails its check leaves a tar
     * that is cut off, which no daemon loads.
     *
     * @throws UncheckedIOException when {@code out} fails
     */
    public void writeArchive(ComposedImage image, String os, String arch, OutputStream out) {
        Platform platform = image.platforms().stream()
                .filter(each -> each.isFor(os, arch))
                .findFirst()
                .orElseThrow(() -> new ImageStoreException(ImageStoreFault.BLOCK_MISSING));
        try {
            new ImageArchive(published).write(IMAGE, image.tag(), platform, out);
        } catch (IOException e) {
            throw new UncheckedIOException("The archive cannot be written", e);
        }
    }

    /**
     * Saves a tiny image where check images go, with a tag like theirs, and reads it back. It asks for the rights of a save
     * and no more. The image is deleted afterwards when the registry allows that: only the deletion asks for the right to
     * it, and {@link #close()} waits some seconds for it.
     */
    public void test(RegistryLogin login) {
        RegistryRepository target = RegistryRepository.own(targets, login, IMAGE, RegistryRepository.PULL_AND_PUSH);
        RegistryRepository removal = RegistryRepository.own(targets, login, IMAGE, RegistryRepository.EVERYTHING);
        new RegistryProbe(target, removal, cleanUp).run();
    }

    private static void requireMore(BooleanSupplier mayContinue) {
        if (!mayContinue.getAsBoolean()) {
            throw new ImageStoreException(ImageStoreFault.STOPPED);
        }
    }

    /** Ends every call that still runs, except the clean-up of a finished test, which has 3 seconds. */
    @Override
    public void close() {
        cleanUp.close();
        sources.close();
        targets.close();
    }
}
