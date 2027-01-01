package dev.codespire.orchestrator.factory;

import dev.codespire.checktools.Tool;
import dev.codespire.checktools.ToolCatalog;
import dev.codespire.checktools.ToolKind;
import dev.codespire.contract.event.ToolImages;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.orchestrator.factory.CheckTools.Readiness;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the tools of a setup mean, with no database. */
class CheckToolsTest {

    private final CheckTools tools = TestCheckTools.with(Set.of(ToolImages.LOCAL), false);

    private static BuildDefaults.Defaults setup(List<String> commands, List<List<String>> picked) {
        return new BuildDefaults.Defaults(1, "main", "codex", "TEST-model", null, "API_KEY", commands,
                BuildDefaults.DEFAULT_VERIFY_SECONDS, "TEST-operator", null, BuildDefaults.COMPOSED, null, picked);
    }

    @Test
    void aSetupWithoutToolsHasNoImages() {
        BuildDefaults.Defaults setup = setup(List.of("a", "b"), null);

        assertEquals(List.of(List.of(), List.of()), setup.verifyTools());
        assertEquals(Optional.empty(), tools.refusal(setup));
        assertEquals(List.of(), tools.images(setup));
    }

    @Test
    void eachCheckGetsItsOwnImageInTheOrderOfTheCommands() {
        BuildDefaults.Defaults setup = setup(List.of("a", "b"), List.of(List.of(), List.of("jdk21")));

        assertEquals(List.of(CheckImage.AGENT, TestCheckTools.JDK_21), tools.images(setup));
    }

    /** A stored id that a later release does not know. The check must not run in the agent image instead. */
    @Test
    void aStoredToolThatTheCatalogDoesNotKnowIsRefusedByName() {
        BuildDefaults.Defaults setup = setup(List.of("a", "b"), List.of(List.of(), List.of("TEST-gone")));

        assertEquals(Optional.of("verify_tools:2:tool_unknown:TEST-gone"), tools.refusal(setup));
        assertThrows(IllegalArgumentException.class, () -> tools.images(setup));
    }

    @Test
    void onlyItsOwnReasonsAreItsRefusals() {
        assertTrue(CheckTools.isRefusal("verify_tools:1:tool_unknown:TEST-gone"));
        assertFalse(CheckTools.isRefusal("verify_timeout_out_of_range"));
    }

    @Test
    void anOfferHasTheWordsOfTheCatalogAndNoImage() {
        List<CheckTools.ToolOffer> offers = tools.offers();

        assertEquals(List.of("jdk21", "jdk25", "maven39", "node22"), offers.stream().map(CheckTools.ToolOffer::id).toList());
        assertNull(offers.getFirst().fault());
        assertEquals("TEST fault sentence.", offers.get(1).fault());
        assertEquals(new CheckTools.ToolOffer("maven39", "TEST Maven 3.9", "TEST Maven 3.9.0", "Java", ToolKind.MAVEN, Set.of(ToolKind.JDK), null),
                offers.get(2));
        assertFalse(offers.toString().contains("registry.invalid"), offers.toString());
    }

    /** The screens show the id of a tool that is not in the map. */
    @Test
    void theShortNamesAreGivenForTheToolsThatAreKnown() {
        assertEquals(Map.of("jdk21", "TEST JDK 21", "node22", "TEST Node 22"),
                tools.names(Stream.of("jdk21", "TEST-gone", "node22", "jdk21")));
    }

    /** Each tool that the app offers has the digest of a published image, so the shipped file offers what it lists. */
    @Test
    void theAppOffersTheShippedCatalog() {
        List<String> offered = new CheckTools().offers().stream().map(CheckTools.ToolOffer::id).toList();

        assertFalse(offered.isEmpty());
        assertEquals(ToolCatalog.shipped().tools().stream().map(Tool::id).toList(), offered);
    }

    @Test
    void readinessFollowsTheWorkersAtWorkAndTheRegistry() {
        Set<ToolImages> both = Set.of(ToolImages.LOCAL, ToolImages.REGISTRY_REQUIRED);

        assertEquals(Readiness.NO_WORKER, TestCheckTools.with(Set.of(), true).readiness());
        assertEquals(Readiness.READY, TestCheckTools.with(Set.of(ToolImages.LOCAL), false).readiness());
        assertEquals(Readiness.REGISTRY_REQUIRED, TestCheckTools.with(Set.of(ToolImages.REGISTRY_REQUIRED), false).readiness());
        assertEquals(Readiness.READY, TestCheckTools.with(Set.of(ToolImages.REGISTRY_REQUIRED), true).readiness());
        assertEquals(Readiness.REGISTRY_REQUIRED, TestCheckTools.with(both, false).readiness(), "the check can go to either");
    }
}
