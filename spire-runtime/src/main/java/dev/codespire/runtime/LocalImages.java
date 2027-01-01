package dev.codespire.runtime;

import java.io.OutputStream;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The images that a runtime keeps itself, for a check image that is in no registry. Only a runtime whose units run on the
 * same daemon has them ({@link RunRuntime#localImages()}).
 *
 * <p>An image that was loaded has no registry digest, so it is named by its image id. That id runs on this daemon only and
 * can be pulled from nowhere.
 */
public interface LocalImages {

    /**
     * @param key the name and the tag that the archive gives the image, for example {@code name:tag}, with no registry
     * @return the id of the image that has this name here, or empty when there is none
     * @throws RuntimeCallFailedException when the runtime did not answer: that is not "no image"
     */
    Optional<String> find(String key);

    /**
     * Loads an archive into the runtime. An archive that fails on the way is not loaded.
     *
     * @param key as in {@link #find}
     * @param archive writes the archive in the form of {@code docker load}; what it throws reaches the caller. It runs in a
     *     thread of its own, which is interrupted when the time is over
     * @param limit for the whole load, from the first byte until the runtime has the image
     * @return the id of the loaded image
     * @throws RuntimeCallFailedException when the runtime did not take the archive within the limit, or has no image of this
     *     name after it
     */
    String load(String key, Consumer<OutputStream> archive, Duration limit);

    /** The operating system that images must be made for, as an image index names it, for example {@code linux}. */
    String os();

    /** The processor that images must be made for, as an image index names it, for example {@code amd64}. */
    String arch();
}
