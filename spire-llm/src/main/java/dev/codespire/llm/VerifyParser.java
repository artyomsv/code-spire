package dev.codespire.llm;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Set;

/**
 * Reads the verify call's answer (review quality increment 7c): {@code {"checks": [{"id": n, "confirmed": false}]}}.
 * Only an explicit {@code false} on a number the prompt gave removes a finding; a missing entry, an unknown number or
 * any other value keeps it, so a muddled answer can only fail open.
 */
public final class VerifyParser {

    private VerifyParser() {
    }

    /**
     * The numbers, from 1 to {@code count}, the answer did not confirm; null when the answer holds no {@code checks}
     * array, so the caller can say the answer could not be read.
     */
    public static Set<Integer> refuted(String answer, int count) {
        JsonNode root = FindingsParser.readLenient(answer);
        if (root == null || !root.path("checks").isArray()) {
            return null;
        }
        Set<Integer> refuted = new HashSet<>();
        for (JsonNode check : root.path("checks")) {
            JsonNode id = check.path("id");
            if (!id.isIntegralNumber() || !id.canConvertToInt()) {
                continue;
            }
            int number = id.intValue();
            if (number >= 1 && number <= count && notConfirmed(check.path("confirmed"))) {
                refuted.add(number);
            }
        }
        return refuted;
    }

    private static boolean notConfirmed(JsonNode confirmed) {
        return (confirmed.isBoolean() && !confirmed.booleanValue())
                || (confirmed.isTextual() && confirmed.asText().strip().equalsIgnoreCase("false"));
    }
}
