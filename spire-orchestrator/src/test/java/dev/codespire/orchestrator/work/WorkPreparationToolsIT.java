package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.TestCheckTools;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The images of the checks are copied into a prepared task, so that its approval covers them. */
@QuarkusTest
@TestSecurity(user = "TEST-prepared-admin", roles = "spire-admin")
class WorkPreparationToolsIT extends WorkPreparedFixture {

    private static final List<String> COMMANDS = List.of("TEST-first", "TEST-second");
    private static final List<CheckImage> IMAGES = List.of(CheckImage.AGENT, TestCheckTools.JDK_21);

    @Inject
    WorkPreparationSweep sweep;

    @Inject
    BuildDefaults defaults;

    @Inject
    WorkPreparationResource registration;

    @Inject
    WorkItemResource items;

    @BeforeEach
    void buildSetup() {
        TestCheckTools.install();
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main"))
                .willReturn(okJson("{\"name\":\"main\",\"commit\":{\"sha\":\"" + "d".repeat(40) + "\"}}")));
        save(List.of(List.of(), List.of("jdk21")));
    }

    private void save(List<List<String>> tools) {
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                COMMANDS, null, null, null, tools), "TEST-prepared-admin");
    }

    @Test
    void theImagesAreBoundAndLeftAloneByALaterSave() throws Exception {
        String id = admit("assisted", 94);

        sweep.sweep();

        WorkPreparation prepared = store.load(id).preparation();
        assertEquals(IMAGES, prepared.checkImages());
        assertEquals(prepared.binding(), store.load(id).gate().artifact(), "the approval names them");
        assertNotEquals(prepared.withCheckImages(null).binding(), prepared.binding());
        save(List.of(List.of(), List.of()));
        assertEquals(IMAGES, store.load(id).preparation().checkImages());
    }

    /** The event has the ids alone. The names come with the answer, and a tool that is gone has none. */
    @Test
    void theItemAnswerNamesTheBoundTools() throws Exception {
        String id = admit("assisted", 99);
        assertEquals(Map.of(), items.get(id).toolNames());
        sweep.sweep();

        assertEquals(Map.of("jdk21", "TEST JDK 21"), items.get(id).toolNames());
        TestCheckTools.installWithoutTools();
        assertEquals(Map.of(), items.get(id).toolNames());
    }

    /** The approval can be given on the ticket. */
    @Test
    void theTicketNamesTheTools() throws Exception {
        String id = admit("assisted", 97);
        sweep.sweep();
        WorkPreparation prepared = store.load(id).preparation();

        assertTrue(WorkPreparationComments.text(prepared).contains("\n- Tools of the checks: `jdk21`\n"));
        assertFalse(WorkPreparationComments.text(prepared.withCheckImages(null)).contains("Tools of the checks"));
    }

    @Test
    void aHandRegistrationHasTheImagesOfTheSetup() throws Exception {
        String id = admit("assisted", 95);

        assertEquals(200, registration.register(id, typed(id)).getStatus());

        assertEquals(IMAGES, store.load(id).preparation().checkImages());
    }

    /** A release can know fewer tools than the one that saved the setup. The check must not run in the agent image. */
    @Test
    void aStoredToolThatIsGoneStopsThePreparation() throws Exception {
        String id = admit("assisted", 96);
        TestCheckTools.installWithoutTools();

        WorkPreparationSweep.Result swept = sweep.prepare(id);

        assertFalse(swept.prepared());
        assertEquals("verify_tools:2:tool_unknown:jdk21", swept.reason());
        Response refused = assertThrows(WebApplicationException.class, () -> registration.register(id, typed(id))).getResponse();
        assertEquals(400, refused.getStatus());
        assertEquals(Map.of("reason", "verify_tools:2:tool_unknown:jdk21"), refused.getEntity());
        assertNull(store.load(id).preparation());
        assertTrue(BuildSetupChecks.settledLocally(swept.reason()), "nobody was asked, so a save repairs it at once");
    }

    /** docs/HISTORY.md, before a rollback. The events are encrypted, so the query lists every item that may have images. */
    @Test
    void theQueryBeforeARollbackListsAPreparedItem() throws Exception {
        String id = admit("assisted", 98);
        sweep.sweep();
        assertEquals(IMAGES, store.load(id).preparation().checkImages());
        String query = GuideText.of("docs/HISTORY.md").part("## Tools of each check in the build setup", "**After the rollback**")
                .blocks("").getFirst().replace(";", "");

        assertEquals(1, count("SELECT count(*) FROM (" + query + ") listed WHERE id=?", id));
        // A prepared item can wait at the specification, for example when the profile switched it off.
        executeWith("UPDATE work_item SET phase='spec' WHERE id=?", id);
        assertEquals(1, count("SELECT count(*) FROM (" + query + ") listed WHERE id=?", id));

        executeWith("UPDATE work_item SET workflow_status='completed' WHERE id=?", id);
        assertEquals(0, count("SELECT count(*) FROM (" + query + ") listed WHERE id=?", id));
    }

    private WorkPreparationResource.Input typed(String id) {
        WorkPreparation prepared = preparation("TEST-prepared-admin");
        return new WorkPreparationResource.Input(store.history(id).size(), prepared.specification(), prepared.plan(),
                prepared.baseBranch(), prepared.baseCommit(), prepared.harness(), prepared.model());
    }
}
