package dev.codespire.runtime;

import java.util.Objects;
import java.util.Set;

/**
 * A login for some images of a verify's checks. It is for these images and for no other one, also when another one is on
 * the same host: two accounts of one registry can have different rights. Kubernetes cannot keep that completely: the kubelet
 * compares the start of the path, so an image whose repository begins with the same text can get the login too.
 *
 * @param images the names that the checks run them by
 */
public record ImagePull(RegistryCredential login, Set<String> images) {

    public ImagePull {
        Objects.requireNonNull(login, "login");
        images = Set.copyOf(images);
    }

    /** Without the login, and without an image: its name has the address of the registry. */
    @Override
    public String toString() {
        return "ImagePull[" + images.size() + " images]";
    }
}
