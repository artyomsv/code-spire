package dev.codespire.contract.event;

/** How a run worker makes the image of a check that has tools ({@link RunWorkerStatus#toolImages}). */
public enum ToolImages {
    /** It loads the image on its own host. A registry is used when there is one, and is not needed. */
    LOCAL,
    /** Every node must be able to pull the image, so it needs a registry to save it in. */
    REGISTRY_REQUIRED
}
