package dev.codespire.contract.llm;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LensAdditionsTest {

    @Test
    void fromReadsEachLensKindIntoItsOwnField() {
        Map<PromptKind, String> rows = Map.of(PromptKind.LENS_SECURITY, "TEST-s", PromptKind.LENS_CORRECTNESS, "TEST-c",
                PromptKind.LENS_RULES, "TEST-r", PromptKind.LENS_TESTS, "TEST-t");
        LensAdditions additions = LensAdditions.from(rows::get);

        assertEquals(new LensAdditions("TEST-s", "TEST-c", "TEST-r", "TEST-t"), additions);
        for (Map.Entry<PromptKind, String> row : rows.entrySet()) {
            assertEquals(row.getValue(), additions.of(row.getKey()));
        }
    }

    @Test
    void nullsAreEmptyAndTextIsStripped() {
        assertEquals(LensAdditions.NONE, new LensAdditions(null, " ", "\n", ""));
        assertEquals("- TEST-line", new LensAdditions("  - TEST-line\n", null, null, null).security());
    }

    @Test
    void aCallKindHasNoAddition() {
        assertThrows(IllegalArgumentException.class, () -> LensAdditions.NONE.of(PromptKind.REVIEW));
    }
}
