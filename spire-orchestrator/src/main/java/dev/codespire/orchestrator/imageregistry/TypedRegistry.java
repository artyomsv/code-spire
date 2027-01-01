package dev.codespire.orchestrator.imageregistry;

import dev.codespire.imagestore.RegistryAddress;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What a person typed, cleaned. {@link RegistryAddress} decides what an address may be; this class only takes off what a
 * browser puts around one, and names which field is wrong.
 *
 * @param secretOrNull null to use the saved one
 */
record TypedRegistry(RegistryAddress address, String username, String secretOrNull) {

    private static final String HTTPS = "https://";

    /** A login is sent as {@code name:secret}, so a colon would cut the name short. */
    private static final Pattern USERNAME = Pattern.compile("[^:\\p{Cntrl}]{1,255}");

    static TypedRegistry of(String address, String path, String username, String secret) {
        String name = username == null ? "" : username.strip();
        RegistryAddress place = place(host(address), path);
        if (!USERNAME.matcher(name).matches()) {
            throw new RegistryRefused(RegistryRefused.USERNAME_INVALID);
        }
        return new TypedRegistry(place, name, secret == null || secret.isBlank() ? null : secret);
    }

    private static String host(String typed) {
        String address = typed == null ? "" : typed.strip();
        if (address.toLowerCase(Locale.ROOT).startsWith(HTTPS)) {
            address = address.substring(HTTPS.length());
        }
        if (address.contains("://")) {
            throw new RegistryRefused(RegistryRefused.NOT_HTTPS);
        }
        address = withoutSlashAtTheEnd(address);
        if (address.contains("/")) {
            throw new RegistryRefused(RegistryRefused.ADDRESS_HAS_PATH);
        }
        return address;
    }

    /** The address is tried alone first, so a refusal names the field that is wrong. */
    private static RegistryAddress place(String host, String typedPath) {
        addressOr(RegistryRefused.ADDRESS_INVALID, host, "");
        String path = withoutSlashAtTheEnd(typedPath == null ? "" : typedPath.strip());
        RegistryAddress address = addressOr(RegistryRefused.PATH_INVALID, host, path.startsWith("/") ? path.substring(1) : path);
        if (address.lacksAnAccount()) {
            throw new RegistryRefused(RegistryRefused.PATH_REQUIRED);
        }
        return address;
    }

    private static RegistryAddress addressOr(String reason, String host, String path) {
        try {
            return RegistryAddress.of(host, path);
        } catch (IllegalArgumentException refused) {
            throw new RegistryRefused(reason);
        }
    }

    private static String withoutSlashAtTheEnd(String text) {
        return text.endsWith("/") ? text.substring(0, text.length() - 1) : text;
    }

    @Override
    public String toString() {
        return "TypedRegistry[hidden]";
    }
}
