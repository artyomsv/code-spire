package dev.codespire.runworker;

import java.util.UUID;

/**
 * The object of a finished build, as its claim named it before anything was uploaded.
 *
 * @param name    relative to the store's path
 * @param dataKey what the build is encrypted with
 */
record HeldObject(String runId, UUID storeId, String name, String dataKey) {

    /** Where the object is. It needs no key, so a key that cannot be read costs only the upload. */
    record Place(UUID storeId, String name) {
    }

    @Override
    public String toString() {
        return "HeldObject[runId=" + runId + ", storeId=" + storeId + ", dataKey=***]";
    }
}
