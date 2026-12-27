package dev.codespire.runworker;

/** What is known of the object of a finished build. */
enum StoreAnswer {
    /** The build is not in a build store: ask the disk. */
    ON_DISK,
    THERE,
    /** The store itself said that there is no such object. */
    MISSING,
    /** Nobody knows. It must never be taken for {@link #MISSING}. */
    NO_ANSWER
}
