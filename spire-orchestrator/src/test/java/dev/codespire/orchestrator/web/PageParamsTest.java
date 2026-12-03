package dev.codespire.orchestrator.web;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PageParamsTest {

    @Test
    void defaultsToTheFirstPageOf50() {
        assertEquals(new PageParams(0, 50), PageParams.parse(null, null));
        assertEquals(new PageParams(0, 50), PageParams.parse("", " "));
    }

    @Test
    void acceptsTheEdges() {
        assertEquals(new PageParams(0, 1), PageParams.parse("0", "1"));
        assertEquals(new PageParams(10, 200), PageParams.parse("10", "200"));
    }

    /** A bad value is refused with a sentence; a clamp would hide a caller's mistake, and a 404 would mislead it. */
    @ParameterizedTest
    @CsvSource({"-1,50", "0,0", "0,201", "abc,50", "0,1.5"})
    void refuses(String offset, String limit) {
        BadRequestException refused = assertThrows(BadRequestException.class, () -> PageParams.parse(offset, limit));
        assertEquals(400, refused.getResponse().getStatus());
        assertEquals(PageParams.REFUSAL, refused.getResponse().getEntity());
    }
}
