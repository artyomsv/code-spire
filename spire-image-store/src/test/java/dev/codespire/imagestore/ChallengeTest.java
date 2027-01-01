package dev.codespire.imagestore;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChallengeTest {

    @Test
    void oneFieldCanHoldSeveral() {
        assertEquals(List.of(new Challenge("Basic", Map.of("realm", "TEST")),
                        new Challenge("Bearer", Map.of("realm", "https://token.test/token", "service", "TEST-service"))),
                Challenge.parse(List.of(
                        "Basic realm=\"TEST\", Bearer realm=\"https://token.test/token\",service=\"TEST-service\"")));
    }

    @Test
    void severalFieldsAreReadInOrder() {
        assertEquals(List.of(new Challenge("Negotiate", Map.of()), new Challenge("Basic", Map.of("realm", "TEST"))),
                Challenge.parse(List.of("Negotiate", "Basic realm=TEST")));
    }

    @Test
    void aCommaOrASchemeInAQuotedValueIsText() {
        assertEquals(List.of(new Challenge("Bearer",
                        Map.of("realm", "a, Basic realm=b", "scope", "repository:team/x:pull,push", "error", "say \"no\""))),
                Challenge.parse(List.of("Bearer realm=\"a, Basic realm=b\" , "
                        + "Scope = \"repository:team/x:pull,push\", error=\"say \\\"no\\\"\"")));
    }

    @Test
    void theFirstValueOfANameCounts() {
        assertEquals("first", Challenge.parse(List.of("Bearer realm=\"first\",realm=\"second\"")).getFirst()
                .parameters().get("realm"));
    }

    @Test
    void aFieldWithoutASchemeOrOfAnAbsurdLengthOffersNothing() {
        assertEquals(List.of(), Challenge.parse(List.of("", " , ", "realm=\"TEST\"", "Bearer realm=\"" + "x".repeat(9_000)
                + "\"")));
    }

    @Test
    void onlyABearerChallengeSaysThatALoginMayNotDoThis() {
        assertTrue(Challenge.parse(List.of("bearer error=\"insufficient_scope\"")).getFirst().isTooLittle());
        assertFalse(Challenge.parse(List.of("Bearer error=\"invalid_token\"")).getFirst().isTooLittle());
        assertFalse(Challenge.parse(List.of("Basic error=\"insufficient_scope\"")).getFirst().isTooLittle());
    }
}
