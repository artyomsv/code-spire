package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.orchestrator.provider.ProviderInput;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A title is shown only while the account and the token that saw it still read the tracker (artyomsv/code-spire#643, ADR-043). */
@QuarkusTest
@TestSecurity(user = "TEST-title-viewer", roles = "spire-viewer")
class WorkItemTitleAccountTest extends WorkItemTitleFixture {
    private UUID replacement;

    /** Runs before the fixture's own cleanup, which removes the first account only. */
    @AfterEach
    void removeReplacement() throws Exception {
        if (replacement == null) return;
        executeWith("UPDATE work_source SET account_id=? WHERE id=?", account, source);
        execute("DELETE FROM scm_provider WHERE id=?", replacement);
    }

    @Test
    void aTitleThatThePreviousAccountSawIsNotServed() throws Exception {
        discoverIdle();
        assertEquals(TITLE, title());

        replaceAccount();

        given().get("/api/work-items?repo=" + repository).then().statusCode(200)
                .body("items.id", equalTo(List.of(itemId))).body("items[0].title", nullValue());
        given().get("/api/work-items/" + itemId).then().statusCode(200).body("title", nullValue());
    }

    /** What the previous account saw is no evidence of a newer title either. */
    @Test
    void theNewAccountStoresWhatItSeesAlsoWithAnOlderTime() throws Exception {
        ObjectNode older = discoverIdle().deepCopy().put("title", RENAMED).put("updated_at", CHANGED.minusSeconds(60).toString());
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(older.toString())));
        replaceAccount();

        scan(older);

        assertEquals(RENAMED, title());
    }

    /** The account's row and its token stay, but the bot is another one. */
    @Test
    void anotherBotOnTheSameAccountHidesTheTitle() throws Exception {
        discoverIdle();

        providers.update(account, input("TEST-other-bot", null));

        assertNull(title());
    }

    /** It may be a narrower token, so the title comes back only when the new token has read the ticket. */
    @Test
    void aNewTokenOfTheSameBotHidesTheTitleUntilItReadsTheTicket() throws Exception {
        ObjectNode idle = discoverIdle();

        providers.update(account, input("TEST-bot", "TEST-new-token"));

        assertNull(title());
        scan(idle);
        assertEquals(TITLE, title());
    }

    @Test
    void anEditThatKeepsTheTokenKeepsTheTitle() throws Exception {
        discoverIdle();

        providers.update(account, input("TEST-bot", null));

        assertEquals(TITLE, title());
    }

    private void replaceAccount() {
        replacement = UUID.fromString(providers.create(input("TEST-bot", "TEST-new-token")).id());
        administration.edit(source, new WorkSourceAdministration.Edit("TEST-source-" + UUID.randomUUID(), replacement, true,
                sources.get(source).orElseThrow().version().source()));
    }

    /** @param token null keeps the stored one */
    private ProviderInput input(String bot, String token) {
        return new ProviderInput("TEST-work-account-" + UUID.randomUUID(), "github", forge.baseUrl(), "bearer", null,
                token, bot, true, List.of(), bot, null, "FACTORY");
    }
}
