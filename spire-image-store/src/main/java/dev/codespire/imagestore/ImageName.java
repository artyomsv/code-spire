package dev.codespire.imagestore;

import dev.codespire.contract.work.ToolBlock;

/** A published part: the registry that has it, its repository there, and its digest. A tag is dropped. */
record ImageName(String host, String repository, String digest) {

    static ImageName of(String reference) {
        if (!ToolBlock.isPinned(reference)) {
            throw new IllegalArgumentException("An image is named with its registry and by digest");
        }
        int at = reference.indexOf('@');
        int slash = reference.indexOf('/');
        String repository = reference.substring(slash + 1, at);
        // After the first slash a colon can only begin a tag: the port of the registry is before it.
        int colon = repository.indexOf(':');
        return new ImageName(reference.substring(0, slash), colon < 0 ? repository : repository.substring(0, colon),
                reference.substring(at + 1));
    }
}
