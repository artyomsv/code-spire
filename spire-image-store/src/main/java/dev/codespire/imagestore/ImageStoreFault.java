package dev.codespire.imagestore;

/**
 * Why an image was not made or saved, as one name of a fixed list. It is all that leaves this module: the address that was
 * called, the login and the answer of a registry never do.
 */
public enum ImageStoreFault {

    /** No usable answer: the name is unknown, the connection or its TLS failed, or the registry has a fault of its own. */
    UNREACHABLE,
    /** The registry does not take the login. */
    REFUSED_LOGIN,
    /** The registry does not let this login write here, or did not keep what was written. */
    REFUSED_WRITE,
    /** The way leads to plain HTTP or to an address that must not be called, so nothing was sent there. */
    FORBIDDEN_ADDRESS,
    /** A published part is not there, cannot be read without a login, or does not exist for a common platform. */
    BLOCK_MISSING,
    /** A published part is not the bytes that were bound, or it has not the form of a base or a tool block. */
    BLOCK_CHANGED,
    /** A time limit passed. */
    TIMED_OUT,
    /** The caller stopped. */
    STOPPED
}
