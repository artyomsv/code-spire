package dev.codespire.contract.scm;

/**
 * Where a CI check says it failed (artyomsv/code-spire#663). The forge's message is left out on purpose: it is the tool's
 * own text and can quote a value or a credential, and a reader without it cannot pass it on.
 *
 * @param path the file, as the check wrote it: untrusted, and not always a file of the repository
 * @param line the first line, or 0 when the check named none
 */
public record CheckAnnotation(String path, int line) {
}
