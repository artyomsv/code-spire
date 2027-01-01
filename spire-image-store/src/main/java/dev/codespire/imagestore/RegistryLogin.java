package dev.codespire.imagestore;

import java.util.Objects;

/** A registry and the login that may write there. */
public record RegistryLogin(RegistryAddress address, String username, String secret) {

    public RegistryLogin {
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(secret, "secret");
    }

    @Override
    public String toString() {
        return "RegistryLogin[hidden]";
    }
}
