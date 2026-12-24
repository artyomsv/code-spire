package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** The stored form of a ticket's label names, before encryption: a JSON array, because a name may hold any character. */
final class LabelNames {
    private static final ObjectMapper JSON = new ObjectMapper();

    private LabelNames() {
    }

    static byte[] encode(Set<String> names) {
        try {
            return JSON.writeValueAsBytes(new TreeSet<>(names));
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("The label names of a ticket cannot be written");
        }
    }

    /** @throws IllegalStateException without a cause, because the message of a parser can quote the names */
    static Set<String> decode(byte[] stored) {
        String[] names;
        try {
            names = JSON.readValue(stored, String[].class);
        } catch (IOException malformed) {
            throw new IllegalStateException("The stored label names are no JSON array of texts");
        }
        if (names == null) throw new IllegalStateException("The stored label names are missing");
        return Arrays.stream(names).filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
    }
}
