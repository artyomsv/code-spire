package dev.codespire.http.usage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeApiSourcesTest {

    @Test
    void anScmSourceIsTheHostAndTheBotId() {
        assertEquals("scm|api.github.com|12345", ForgeApiSources.scm("https://api.github.com/", "12345"));
    }

    @Test
    void anEnterpriseBaseUrlGivesItsHostNotItsPath() {
        assertEquals("scm|ghe.example|7", ForgeApiSources.scm("https://GHE.example/api/v3", "7"));
    }

    @Test
    void aNamedPortIsPartOfTheHost() {
        assertEquals("scm|localhost:8089|7", ForgeApiSources.scm("http://localhost:8089", "7"));
    }

    @Test
    void aBlankBotIdIsUnidentified() {
        assertEquals("unidentified|api.github.com", ForgeApiSources.scm("https://api.github.com", ""));
        assertEquals("unidentified|api.github.com", ForgeApiSources.scm("https://api.github.com", null));
    }

    @Test
    void aContextSourceIsTheHostAndTheProviderId() {
        assertEquals("context|api.github.com|p-1", ForgeApiSources.context("https://api.github.com", "p-1"));
        assertEquals("unidentified|api.github.com", ForgeApiSources.context("https://api.github.com", " "));
    }

    @Test
    void anUnreadableBaseUrlStillGivesASource() {
        assertEquals("unidentified|unknown-host", ForgeApiSources.unidentified("not a url"));
    }

    @Test
    void onlyAnUnidentifiedSourceIsUnidentified() {
        assertTrue(ForgeApiSources.isUnidentified("unidentified|api.github.com"));
        assertFalse(ForgeApiSources.isUnidentified("scm|api.github.com|1"));
    }
}
