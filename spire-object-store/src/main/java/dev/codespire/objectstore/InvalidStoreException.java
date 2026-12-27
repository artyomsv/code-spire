package dev.codespire.objectstore;

/**
 * A value of the store's settings breaks a rule. The message says which rule, in words for the person who typed it, and
 * never repeats the value: an address can hold a password.
 */
public final class InvalidStoreException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    public InvalidStoreException(String message) {
        super(message);
    }
}
