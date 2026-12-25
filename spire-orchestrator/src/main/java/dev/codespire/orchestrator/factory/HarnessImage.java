package dev.codespire.orchestrator.factory;

/**
 * Which agent image a run asks for: a harness, and the toolchain image an operator listed for it.
 *
 * @param toolchain a name from {@link ToolchainImages}, or null for the harness's own image
 */
public record HarnessImage(String harness, String toolchain) {

    public HarnessImage {
        toolchain = toolchain == null || toolchain.isBlank() ? null : toolchain.strip();
    }

    /** What the cache of read images files this under: the harness's own row, or one beside it. */
    String key() {
        return toolchain == null ? harness : harness + "/" + toolchain;
    }
}
