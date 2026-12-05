package dev.codespire.llm;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The verify call's answer (review quality increment 7c): only an explicit false removes, everything else keeps. */
class VerifyParserTest {

    @Test
    void anExplicitFalseRemovesItsFinding() {
        assertEquals(Set.of(2), VerifyParser.refuted("""
                {"checks": [{"id": 1, "confirmed": true}, {"id": 2, "confirmed": false, "reason": "TEST"}]}""", 3));
    }

    @Test
    void aFalseGivenAsTextRemovesToo() {
        assertEquals(Set.of(1), VerifyParser.refuted("""
                {"checks": [{"id": 1, "confirmed": "false"}]}""", 1));
    }

    @Test
    void anythingElseKeepsTheFinding() {
        assertEquals(Set.of(), VerifyParser.refuted("""
                {"checks": [{"id": 9, "confirmed": false}, {"id": 0, "confirmed": false},
                            {"id": "1", "confirmed": false}, {"id": 2}, {"id": 3, "confirmed": "maybe"},
                            {"id": 1.5, "confirmed": false}]}""", 3));
    }

    @Test
    void anAnswerWithNoChecksCannotBeRead() {
        assertNull(VerifyParser.refuted("{\"summary\": \"TEST\", \"findings\": []}", 2));
        assertNull(VerifyParser.refuted("TEST not json", 2));
        assertNull(VerifyParser.refuted(null, 2));
    }

    @Test
    void anEmptyChecksListRemovesNothing() {
        assertEquals(Set.of(), VerifyParser.refuted("{\"checks\": []}", 2));
    }
}
