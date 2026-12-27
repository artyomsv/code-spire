package dev.codespire.objectstore;

/**
 * A call to the store failed. It holds the {@link StoreFault} and nothing else. The failure of the client library is left
 * out on purpose, also as the cause: its text can hold the server's answer or the called address, and with a signed link
 * that address is a secret.
 */
public final class ObjectStoreException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final StoreFault fault;

    public ObjectStoreException(StoreFault fault) {
        super("The object store call failed: " + fault.wireName());
        this.fault = fault;
    }

    public StoreFault fault() {
        return fault;
    }
}
