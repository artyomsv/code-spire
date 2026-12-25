package dev.codespire.orchestrator.web;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchTextTest {

    @Test
    void aBlankTextIsNoSearch() {
        assertNull(SearchText.parse(null));
        assertNull(SearchText.parse("  "));
    }

    /** Without its control character this search would have no words, and find everything. */
    @Test
    void aControlCharacterIsNoSpace() {
        assertFalse(SearchText.parse("\u0000").isInNumber("42"));
        assertTrue(SearchText.parse("\u0000").isIn("TEST \u0000 mark"));
    }

    /** The limit is on the words, not on the spaces around them. */
    @Test
    void spacesAroundTheWordsAreNotCounted() {
        assertTrue(SearchText.parse(" " + "x".repeat(200) + " ").isIn("x".repeat(200)));
    }

    @Test
    void findsTheTrimmedWordsAnywhereInEitherLetterCase() {
        SearchText words = SearchText.parse(" Signing KEY ");

        assertTrue(words.isIn("TEST rotate the signing key now"));
        assertFalse(words.isIn("TEST key signing"));
        assertFalse(words.isIn(null));
    }

    @Test
    void aNumberIsFoundWithOrWithoutItsMark() {
        assertTrue(SearchText.parse("#42").isInNumber("42"));
        assertTrue(SearchText.parse("42").isInNumber("42"));
        assertTrue(SearchText.parse("#42").isIn("TEST after #42"));
        assertFalse(SearchText.parse("#42").isIn("TEST 42 items"));
        assertFalse(SearchText.parse("#").isInNumber("42"));
        assertFalse(SearchText.parse("#42").isInNumber(null));
    }

    /** The last letter of the word has a lower case form of its own. */
    @Test
    void lettersWithTwoLowerCaseFormsAreOneLetter() {
        assertTrue(SearchText.parse("\u03bf\u03b4\u03bf\u03c3").isIn("TEST \u039f\u0394\u039f\u03a3"));
        assertTrue(SearchText.parse("\u03bf\u03b4\u03bf\u03c3").isIn("TEST \u03bf\u03b4\u03bf\u03c2"));
    }

    @Test
    void refusesALongSearchAndDoesNotRepeatIt() {
        BadRequestException refused = assertThrows(BadRequestException.class, () -> SearchText.parse("x".repeat(201)));

        assertEquals(400, refused.getResponse().getStatus());
        assertEquals(LikePattern.REFUSAL, refused.getResponse().getEntity());
    }

    @Test
    void doesNotShowItsWordsWhenItIsPrinted() {
        assertFalse(SearchText.parse("TEST-secret").toString().toUpperCase().contains("TEST-SECRET"));
    }
}
