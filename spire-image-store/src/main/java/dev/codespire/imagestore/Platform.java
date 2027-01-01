package dev.codespire.imagestore;

import java.util.List;

/** A composed image for one operating system and processor: its own two documents, and the layers it points to. */
public record Platform(String os, String arch, byte[] manifest, byte[] config, List<Layer> layers) {

    public Platform {
        manifest = manifest.clone();
        config = config.clone();
        layers = List.copyOf(layers);
    }

    boolean isFor(String otherOs, String otherArch) {
        return os.equals(otherOs) && arch.equals(otherArch);
    }

    @Override
    public byte[] manifest() {
        return manifest.clone();
    }

    @Override
    public byte[] config() {
        return config.clone();
    }
}
