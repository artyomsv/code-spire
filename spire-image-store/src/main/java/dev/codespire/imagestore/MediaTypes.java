package dev.codespire.imagestore;

import java.util.Set;

/** The names of image documents. A part may have Docker's older names: the bytes behind both are the same. */
final class MediaTypes {

    static final String INDEX = "application/vnd.oci.image.index.v1+json";

    static final String MANIFEST = "application/vnd.oci.image.manifest.v1+json";

    static final String CONFIG = "application/vnd.oci.image.config.v1+json";

    static final String LAYER = "application/vnd.oci.image.layer.v1.tar+gzip";

    /** What a published layer may be. All are made with gzip, and {@link #LAYER} is what they are called afterwards. */
    static final Set<String> GZIP_LAYERS = Set.of(LAYER, "application/vnd.docker.image.rootfs.diff.tar.gzip");

    /** What is asked for as a manifest: a registry answers "not there" for a kind that is not in the list. */
    static final String ANY_MANIFEST = String.join(", ", INDEX, MANIFEST,
            "application/vnd.docker.distribution.manifest.list.v2+json",
            "application/vnd.docker.distribution.manifest.v2+json");

    private MediaTypes() {
    }
}
