package dev.codespire.checktools;

import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.AbstractList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ToolChoiceTest {

    private final ToolCatalog catalog = testCatalog();

    private static ToolCatalog testCatalog() {
        try (InputStream file = ToolChoiceTest.class.getResourceAsStream("/test-check-tools.yaml")) {
            return ToolCatalog.parse(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Optional<String> refusal(String... ids) {
        return ToolChoice.refusal(catalog, List.of(ids));
    }

    @Test
    void theSameToolsGiveTheSameKeyInAnyOrder() {
        assertEquals(ToolChoice.image(catalog, List.of("maven39", "jdk21")).key(),
                ToolChoice.image(catalog, List.of("jdk21", "maven39")).key());
    }

    @Test
    void refusals() {
        assertEquals(Optional.of("tool_unknown:nope"), refusal("nope"));
        assertEquals(Optional.of("tool_kind_twice:JDK"), refusal("jdk21", "jdk25"));
        assertEquals(Optional.of("tool_kind_twice:JDK"), refusal("jdk21", "jdk21"));
        assertEquals(Optional.of("tool_needs:TEST Maven 3.9:JDK"), refusal("maven39"), "a person reads this name");
        assertEquals(Optional.empty(), refusal("jdk21", "maven39"));
        assertEquals(Optional.empty(), refusal("maven39", "jdk25"));
    }

    @Test
    void anUnknownToolIsNamedBeforeAKindTwiceAndThatBeforeAMissingNeed() {
        assertEquals(Optional.of("tool_unknown:nope"), refusal("jdk21", "jdk25", "yarn4", "nope"));
        assertEquals(Optional.of("tool_kind_twice:JDK"), refusal("yarn4", "jdk21", "jdk25"));
    }

    @Test
    void theFirstToolOfTheListIsNamed() {
        assertEquals(Optional.of("tool_unknown:b"), refusal("b", "a"));
        assertEquals(Optional.of("tool_needs:TEST Yarn 4:NODE"), refusal("yarn4", "maven39"));
        assertEquals(Optional.of("tool_needs:TEST Maven 3.9:JDK"), refusal("maven39", "yarn4"));
    }

    @Test
    void noListOfToolsIsTheAgentImage() {
        assertEquals(CheckImage.AGENT, ToolChoice.image(catalog, List.of()));
    }

    @Test
    void theImageIsTheCatalogBaseWithTheChosenBlocks() {
        CheckImage image = ToolChoice.image(catalog, List.of("maven39", "jdk21"));

        assertEquals(catalog.base(), image.base());
        assertEquals(List.of("jdk21", "maven39"), image.blocks().stream().map(ToolBlock::id).toList());
    }

    @Test
    void aRefusedListHasNoImage() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ToolChoice.image(catalog, List.of("maven39")));

        assertEquals("This list of tools is refused", refused.getMessage());
    }

    @Test
    void theExceptionDoesNotRepeatWhatWasTyped() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ToolChoice.image(catalog, List.of("TEST-typed")));

        assertFalse(refused.getMessage().contains("TEST-typed"), refused.getMessage());
    }

    @Test
    void theImageIsMadeOfTheListThatWasChecked() {
        List<String> changing = new AbstractList<>() {
            private int reads;

            @Override
            public String get(int index) {
                return reads++ == 0 ? "jdk21" : "maven39";
            }

            @Override
            public int size() {
                return 1;
            }
        };

        assertEquals(List.of("jdk21"),
                ToolChoice.image(catalog, changing).blocks().stream().map(ToolBlock::id).toList());
    }
}
