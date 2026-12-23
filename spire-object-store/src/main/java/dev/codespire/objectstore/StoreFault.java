package dev.codespire.objectstore;

/**
 * Why a call to the store failed, as one name of a fixed list. It is all that leaves this module: the text of the server
 * and the address that was called never do, because either can hold a key's name or a signed link.
 */
public enum StoreFault {

    /** No answer: the name is unknown, the connection was refused or cut, or a time limit passed. */
    UNREACHABLE("unreachable"),
    /** The TLS handshake failed, or the server speaks no TLS. */
    TLS("tls"),
    /** The store refused the keys, or they may not do this. */
    ACCESS_DENIED("access_denied"),
    NO_SUCH_BUCKET("no_such_bucket"),
    /** The bucket is in another region than the one that was given. */
    REGION_MISMATCH("region_mismatch"),
    /**
     * The store answers "access denied" for an object that does not exist. The key needs the right to list the bucket;
     * without it a lost object and a refused key look the same.
     */
    CANNOT_TELL_MISSING("cannot_tell_missing"),
    /** The name leads to an address that must not be called, so nothing was sent ({@link dev.codespire.secrets.NetworkAddresses}). */
    ADDRESS_REFUSED("address_refused"),
    /** Any other answer. */
    OTHER("other");

    private final String wireName;

    StoreFault(String wireName) {
        this.wireName = wireName;
    }

    /** The name in an API answer. */
    public String wireName() {
        return wireName;
    }
}
