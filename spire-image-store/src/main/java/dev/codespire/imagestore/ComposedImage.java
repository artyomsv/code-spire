package dev.codespire.imagestore;

import java.util.List;

/**
 * A check image that was made from published parts. It holds documents only: the layers are where they were published.
 *
 * @param key       the name that the parts give it, equal for equal parts
 * @param digest    the digest of {@code index}, by which a check runs it
 * @param index     the list of its platforms
 * @param platforms the platforms that every part has
 */
public record ComposedImage(String key, String digest, byte[] index, List<Platform> platforms) {

    /** A tag has no room for a whole key. */
    private static final int TAG_LENGTH = 40;

    /** The image is kept and given to every caller, so nobody may change its bytes. */
    public ComposedImage {
        index = index.clone();
        platforms = List.copyOf(platforms);
    }

    @Override
    public byte[] index() {
        return index.clone();
    }

    /** The name and the tag that {@link ImageStore#writeArchive} gives the image in a daemon, with no registry. */
    public String localName() {
        return ImageStore.IMAGE + ":" + tag();
    }

    /**
     * Whether an image of a daemon is this very image. A daemon names an image by its configuration. With the containerd image
     * store, the default of a new Docker 29, it names it by what the archive's index lists, and ours lists the manifest of the
     * one platform.
     *
     * @param id   as the daemon says it
     * @param os   the platform of the daemon, with {@code arch}
     */
    public boolean isLoadedAs(String id, String os, String arch) {
        return platforms.stream().filter(each -> each.isFor(os, arch))
                .anyMatch(each -> id.equals(Digests.of(each.config())) || id.equals(Digests.of(each.manifest())));
    }

    /** The tag that keeps the image from a registry's clean-up. Nothing asks for the image by it. */
    String tag() {
        return tagOf(key);
    }

    /** @param key hexadecimal */
    static String tagOf(String key) {
        return key.substring(0, TAG_LENGTH);
    }
}
