package dev.codespire.runworker;

import java.util.UUID;

/**
 * The object of a finished build, as its claim named it before anything was uploaded.
 *
 * @param name     relative to the store's path
 * @param dataKey  what the build is encrypted with
 * @param isStored whether the store confirmed it: only then is it read
 */
record HeldObject(String runId, UUID storeId, String name, String dataKey, boolean isStored) {

    @Override
    public String toString() {
        return "HeldObject[runId=" + runId + ", storeId=" + storeId + ", isStored=" + isStored + ", dataKey=***]";
    }
}
