package dev.codespire.http.usage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeApiSourcesTest {

    private static final String API = "https://api.example.invalid";

    @Test
    void anScmSourceIsTheHostAndTheBotId() {
        assertEquals("scm|api.example.invalid|TEST-100", ForgeApiSources.scm(API + "/", "TEST-100"));
    }

    @Test
    void anEnterpriseBaseUrlGivesItsHostNotItsPath() {
        assertEquals("scm|ghe.example.invalid|TEST-7",
                ForgeApiSources.scm("https://GHE.example.invalid/api/v3", "TEST-7"));
    }

    @Test
    void aNamedPortIsPartOfTheHost() {
        assertEquals("scm|localhost:8089|TEST-7", ForgeApiSources.scm("http://localhost:8089", "TEST-7"));
    }

    @Test
    void aBlankBotIdIsUnidentified() {
        assertEquals("unidentified|api.example.invalid", ForgeApiSources.scm(API, ""));
        assertEquals("unidentified|api.example.invalid", ForgeApiSources.scm(API, null));
    }

    @Test
    void aContextSourceIsTheHostAndTheProviderId() {
        assertEquals("context|api.example.invalid|TEST-p-1", ForgeApiSources.context(API, "TEST-p-1"));
        assertEquals("unidentified|api.example.invalid", ForgeApiSources.context(API, " "));
    }

    @Test
    void anUnreadableOrMissingBaseUrlStillGivesASource() {
        assertEquals("unidentified|unknown-host", ForgeApiSources.unidentified("not a url"));
        assertEquals("unidentified|unknown-host", ForgeApiSources.unidentified(null));
    }

    @Test
    void onlyAnUnidentifiedSourceIsUnidentified() {
        assertTrue(ForgeApiSources.isUnidentified("unidentified|api.example.invalid"));
        assertFalse(ForgeApiSources.isUnidentified("scm|api.example.invalid|TEST-1"));
    }
}
