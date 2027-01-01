package dev.codespire.runworker;

import dev.codespire.contract.work.CheckImage;
import dev.codespire.imagestore.ComposedImage;
import dev.codespire.imagestore.ImageStore;
import dev.codespire.imagestore.RegistryLogin;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.io.OutputStream;

/**
 * The one {@link ImageStore} of this worker. It keeps its connections and what it has read until the worker ends.
 *
 * <p>A {@code Singleton}, because the proxy of an application-scoped bean runs the constructor a second time.
 */
@Singleton
public class CheckImageStore {

    private final ImageStore store;

    @Inject
    public CheckImageStore() {
        this(new ImageStore());
    }

    CheckImageStore(ImageStore store) {
        this.store = store;
    }

    ComposedImage compose(CheckImage image) {
        return store.compose(image);
    }

    /** An interrupt of the calling thread ends the copy. */
    String save(ComposedImage image, RegistryLogin login) {
        return store.save(image, login, () -> true);
    }

    void writeArchive(ComposedImage image, DaemonPlatform platform, OutputStream out) {
        store.writeArchive(image, platform.os(), platform.arch(), out);
    }

    /** What a Docker daemon runs images for. */
    record DaemonPlatform(String os, String arch) {
    }

    @PreDestroy
    void close() {
        store.close();
    }
}
