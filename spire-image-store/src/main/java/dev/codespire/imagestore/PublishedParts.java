package dev.codespire.imagestore;

/** Reads the documents of published images. It gives what the registry said; the caller checks it against the digest. */
interface PublishedParts {

    byte[] manifest(ImageName part, String digest);

    byte[] config(ImageName part, String digest);
}
