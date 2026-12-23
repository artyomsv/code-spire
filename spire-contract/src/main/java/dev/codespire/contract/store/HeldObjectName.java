package dev.codespire.contract.store;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The name of a finished build in a build store, below the store's path. The orchestrator and the run worker both ask
 * for it. It holds no part of the run id, which can name a repository.
 */
public final class HeldObjectName {

    private static final String FILE = "handoff.v1";

    private HeldObjectName() {
    }

    public static String of(String runId) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("a finished build is named after its run");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(runId.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest) + "/" + FILE;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java has SHA-256", impossible);
        }
    }
}
