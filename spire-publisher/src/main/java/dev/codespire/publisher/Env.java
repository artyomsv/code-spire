package dev.codespire.publisher;

import java.util.Map;

/** Environment reads shared by the two entrypoints. No defaults for anything an operator decides. */
final class Env {

    static final class Missing extends IllegalStateException {
        private Missing(String name) {
            super(name.matches("SPIRE_[A-Z0-9_]+") ? name + " is required and was not set" : "Missing setting");
        }
    }

    static String diagnostic(Throwable failure, String fallback) {
        return failure instanceof Missing missing ? missing.getMessage() : fallback;
    }

    private Env() {
    }

    /**
     * @throws IllegalStateException naming the variable — never its value, which may be a secret
     */
    static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            throw new Missing(name);
        }
        return value;
    }
}
