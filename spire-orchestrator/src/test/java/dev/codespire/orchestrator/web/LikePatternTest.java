package dev.codespire.orchestrator.web;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LikePatternTest {

    @Test
    void escapesEveryWildcardAndTheEscape() {
        assertEquals("%50\\%\\_off\\\\x%", LikePattern.contains("50%_off\\x"));
    }

    @Test
    void wrapsPlainText() {
        assertEquals("%abc%", LikePattern.contains("abc"));
    }

    @Test
    void refusesALongSearch() {
        BadRequestException refused = assertThrows(BadRequestException.class, () -> LikePattern.contains("x".repeat(201)));
        assertEquals(400, refused.getResponse().getStatus());
    }
}
