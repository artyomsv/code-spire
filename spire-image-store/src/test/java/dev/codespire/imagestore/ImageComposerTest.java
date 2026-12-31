package dev.codespire.imagestore;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ImageComposerTest {

    private final Published published = new Published(TestNetwork.SOURCE);

    @Test
    void theSameToolsGiveTheSameBytes() {
        CheckImage image = published.javaAndMaven();

        ComposedImage first = new ImageComposer(published).compose(image);
        ComposedImage second = new ImageComposer(published).compose(image);

        assertArrayEquals(first.index(), second.index());
        assertEquals(first.digest(), second.digest());
        assertEquals(Digests.of(first.index()), first.digest());
        assertEquals(image.key(), first.key());
    }

    @Test
    void anImageThatWasMadeIsNotReadAgain() {
        CheckImage image = published.javaAndMaven();
        ImageComposer composer = new ImageComposer(published);
        ComposedImage first = composer.compose(image);
        int reads = published.reads;

        assertSame(first, composer.compose(image));
        assertEquals(reads, published.reads);
    }

    /** One caller could change the bytes for every later one. */
    @Test
    void aCallerCannotChangeAnImageThatIsKept() {
        ImageComposer composer = new ImageComposer(published);
        CheckImage image = published.small();
        composer.compose(image).index()[0] = 0;
        composer.compose(image).platforms().getFirst().manifest()[0] = 0;
        composer.compose(image).platforms().getFirst().config()[0] = 0;

        ComposedImage kept = composer.compose(image);
        assertEquals('{', kept.index()[0]);
        assertEquals('{', kept.platforms().getFirst().manifest()[0]);
        assertEquals('{', kept.platforms().getFirst().config()[0]);
    }

    @Test
    void layersAreTheBaseThenTheBlocksInKeyOrder() {
        CheckImage image = published.javaAndMaven();
        List<String> expected = Stream.of(image.base(), image.blocks().get(0).image(), image.blocks().get(1).image())
                .flatMap(part -> published.layersOf(part, "arm64").stream()).toList();
        assertEquals("jdk21", image.blocks().getFirst().id());

        Platform arm = platform(new ImageComposer(published).compose(image), "arm64");

        assertEquals(4, expected.size());
        assertEquals(expected, arm.layers().stream().map(Layer::digest).toList());
        assertEquals(expected, texts(Published.json(arm.manifest()).path("layers"), "digest"));
        assertEquals("team/base", arm.layers().getFirst().repository());
        assertEquals("team/maven", arm.layers().getLast().repository());
        assertEquals(4, Published.json(arm.config()).path("rootfs").path("diff_ids").size());
    }

    @Test
    void thePathOfTheBlocksComesBeforeThePathOfTheBase() {
        JsonNode config = config(new ImageComposer(published).compose(published.javaAndMaven()));

        assertEquals("[\"PATH=/opt/spire/tools/jdk/21/bin:/opt/spire/tools/maven/3.9/bin:/usr/bin:/bin\","
                + "\"LANG=C\",\"JAVA_HOME=/opt/spire/tools/jdk/21\"]", config.path("config").path("Env").toString());
    }

    @Test
    void theImageRunsAsTheUserOfChecksAndStartsNothing() {
        JsonNode config = config(new ImageComposer(published).compose(published.small()));

        assertEquals("1001", config.path("config").path("User").asText());
        assertEquals("/workspace", config.path("config").path("WorkingDir").asText());
        assertFalse(config.path("config").has("Entrypoint"));
        assertFalse(config.path("config").has("Cmd"));
        assertEquals("1970-01-01T00:00:00Z", config.path("created").asText());
    }

    /** Each document in the chain, because a check that is missing for one lets false layers in. */
    @Test
    void aManifestThatDoesNotMatchItsBoundDigestIsBlockChanged() {
        CheckImage image = published.small();
        String block = image.blocks().getFirst().image();

        published.change(published.manifests, Published.digestOf(block), "\"schemaVersion\":2", "\"schemaVersion\":3");
        assertFault(ImageStoreFault.BLOCK_CHANGED, image);
        published.change(published.manifests, Published.digestOf(block), "\"schemaVersion\":3", "\"schemaVersion\":2");
        new ImageComposer(published).compose(image);

        String manifest = published.manifestOf(block, "amd64");
        published.change(published.manifests, manifest, "\"schemaVersion\":2", "\"schemaVersion\":3");
        assertFault(ImageStoreFault.BLOCK_CHANGED, image);
        published.change(published.manifests, manifest, "\"schemaVersion\":3", "\"schemaVersion\":2");
        new ImageComposer(published).compose(image);

        published.change(published.blobs, published.configOf(block, "amd64"), "\"amd64\"", "\"amd65\"");
        assertFault(ImageStoreFault.BLOCK_CHANGED, image);
    }

    @Test
    void aDocumentOfAnotherSizeThanItsNameSaysIsBlockChanged() {
        published.addedToSize = 1;

        assertFault(ImageStoreFault.BLOCK_CHANGED, published.small());
    }

    @Test
    void onlyPlatformsThatEveryPartHasAreInTheIndex() {
        String base = published.image("team/base", 1, Published.BASE_ENVIRONMENT, "amd64", "arm64");
        ToolBlock onlyAmd = block(published.image("team/jdk", 1, List.of(), "amd64"));

        ComposedImage composed = new ImageComposer(published).compose(new CheckImage(base, List.of(onlyAmd)));

        assertEquals(List.of("amd64"), composed.platforms().stream().map(Platform::arch).toList());
        JsonNode entries = Published.json(composed.index()).path("manifests");
        assertEquals(1, entries.size());
        assertEquals("amd64", entries.get(0).path("platform").path("architecture").asText());
        assertEquals(Digests.of(composed.platforms().getFirst().manifest()), entries.get(0).path("digest").asText());
    }

    /** Two parts with the same gap would share it, and the image would be for no processor at all. */
    @ParameterizedTest
    @CsvSource({"'', amd64", "linux, ''", "linux, amd64/v2"})
    void anEntryWithoutAUsablePlatformIsRefused(String system, String arch) {
        published.system = system;
        String base = published.image("team/base", 1, Published.BASE_ENVIRONMENT, arch);
        ToolBlock tool = block(published.image("team/jdk", 1, List.of(), arch));

        assertFault(ImageStoreFault.BLOCK_CHANGED, new CheckImage(base, List.of(tool)));
    }

    @Test
    void aBuildersNotesAreNoPlatform() {
        published.notes = 2;

        ComposedImage composed = new ImageComposer(published).compose(published.small());

        assertEquals(List.of("amd64"), composed.platforms().stream().map(Platform::arch).toList());
    }

    @Test
    void partsWithoutACommonPlatformAreBlockMissing() {
        String base = published.image("team/base", 1, Published.BASE_ENVIRONMENT, "arm64");
        ToolBlock onlyAmd = block(published.image("team/jdk", 1, List.of(), "amd64"));

        assertFault(ImageStoreFault.BLOCK_MISSING, new CheckImage(base, List.of(onlyAmd)));
    }

    @Test
    void aToolOfTwoLayersIsRefused() {
        String base = published.image("team/base", 1, Published.BASE_ENVIRONMENT, "amd64");

        assertFault(ImageStoreFault.BLOCK_CHANGED,
                new CheckImage(base, List.of(block(published.image("team/jdk", 2, List.of(), "amd64")))));
    }

    @Test
    void aLayerThatNoArchiveCanHoldIsRefused() {
        published.addedToLayerSize = 1L << 33;

        assertFault(ImageStoreFault.BLOCK_CHANGED, published.small());
    }

    @Test
    void aLayerThatIsNotGzipIsRefused() {
        published.layerType = "application/vnd.oci.image.layer.v1.tar+zstd";

        assertFault(ImageStoreFault.BLOCK_CHANGED, published.small());
    }

    private void assertFault(ImageStoreFault fault, CheckImage image) {
        ImageComposer composer = new ImageComposer(published);
        assertEquals(fault, assertThrows(ImageStoreException.class, () -> composer.compose(image)).fault());
    }

    private static ToolBlock block(String image) {
        return new ToolBlock("jdk21", image, List.of("/opt/spire/tools/jdk/21/bin"), Map.of());
    }

    private static Platform platform(ComposedImage image, String arch) {
        return image.platforms().stream().filter(each -> each.arch().equals(arch)).findFirst().orElseThrow();
    }

    private static JsonNode config(ComposedImage image) {
        return Published.json(platform(image, "amd64").config());
    }

    private static List<String> texts(JsonNode list, String field) {
        List<String> texts = new ArrayList<>();
        list.forEach(entry -> texts.add(entry.path(field).asText()));
        return texts;
    }
}
