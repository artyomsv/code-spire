package dev.codespire.imagestore;

/**
 * One gzip layer of a composed image, and where it is published.
 *
 * @param host       the registry that has it
 * @param repository its repository there
 */
public record Layer(String host, String repository, String digest, long size) {
}
