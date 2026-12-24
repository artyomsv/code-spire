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

/** A title is shown only while the account that saw it still reads the tracker (artyomsv/code-spire#643, ADR-043). */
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

    /** The account's row stays, but its new token belongs to someone else. */
    @Test
    void anotherBotOnTheSameAccountHidesTheTitle() throws Exception {
        discoverIdle();

        providers.update(account, input("TEST-other-bot"));

        assertNull(title());
    }

    @Test
    void aNewTokenOfTheSameBotKeepsTheTitle() throws Exception {
        discoverIdle();

        providers.update(account, input("TEST-bot"));

        assertEquals(TITLE, title());
    }

    private void replaceAccount() {
        replacement = UUID.fromString(providers.create(input("TEST-bot")).id());
        administration.edit(source, new WorkSourceAdministration.Edit("TEST-source-" + UUID.randomUUID(), replacement, true,
                sources.get(source).orElseThrow().version().source()));
    }

    private ProviderInput input(String bot) {
        return new ProviderInput("TEST-work-account-" + UUID.randomUUID(), "github", forge.baseUrl(), "bearer", null,
                "TEST-new-token", bot, true, List.of(), bot, null, "FACTORY");
    }
}
