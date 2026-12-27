package dev.codespire.objectstore;

/**
 * The key pair of a store. {@code toString} masks both: a record prints every component, and a log line with the record
 * in it is easy to write.
 */
public record StoreKeys(String accessKey, String secretKey) {

    private static final int MAX_LENGTH = 512;

    /** @throws InvalidStoreException when one is empty, too long, or holds a character that no key has */
    public StoreKeys {
        accessKey = valid(accessKey, "access key");
        secretKey = valid(secretKey, "secret key");
    }

    /** A space or a line break inside a key is a mistake of the copy, and a line break could add a header. */
    private static String valid(String typed, String name) {
        String key = typed == null ? "" : typed.strip();
        if (key.isEmpty()) {
            throw new InvalidStoreException("The " + name + " is empty.");
        }
        if (key.length() > MAX_LENGTH) {
            throw new InvalidStoreException("The " + name + " is longer than " + MAX_LENGTH + " characters.");
        }
        if (!key.chars().allMatch(c -> c > ' ' && c < 0x7F)) {
            throw new InvalidStoreException("The " + name + " has a space or a character that no key has.");
        }
        return key;
    }

    @Override
    public String toString() {
        return "StoreKeys[***]";
    }
}
