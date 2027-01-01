package dev.codespire.orchestrator.factory;

import dev.codespire.checktools.ToolCatalog;
import dev.codespire.contract.event.ToolImages;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;
import dev.codespire.orchestrator.imageregistry.ImageRegistries;
import dev.codespire.orchestrator.work.RunWorkers;
import io.quarkus.test.junit.QuarkusMock;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** {@link CheckTools} with tools of its own, so that no test depends on a release or can reach an image. Every address and digest is false. */
public final class TestCheckTools {

    private static final String BASE = image("base", '0');

    /** Two JDKs, a Maven that needs one, and a Node. */
    static final ToolCatalog CATALOG = ToolCatalog.parse(new ByteArrayInputStream("""
            base: %s
            tools:
              - id: jdk21
                name: TEST JDK 21
                label: TEST JDK 21.0
                group: Java
                kind: JDK
                image: %s
                path: [/opt/spire/tools/jdk/21/bin]
                environment:
                  JAVA_HOME: /opt/spire/tools/jdk/21
              - id: jdk25
                name: TEST JDK 25
                label: TEST JDK 25.0
                group: Java
                kind: JDK
                image: %s
                path: [/opt/spire/tools/jdk/25/bin]
                fault: TEST fault sentence.
              - id: maven39
                name: TEST Maven 3.9
                label: TEST Maven 3.9.0
                group: Java
                kind: MAVEN
                needs: [JDK]
                image: %s
                path: [/opt/spire/tools/maven/3.9/bin]
              - id: node22
                name: TEST Node 22
                label: TEST Node 22.0
                group: Node
                kind: NODE
                image: %s
                path: [/opt/spire/tools/node/22/bin]
            """.formatted(BASE, image("jdk21", '1'), image("jdk25", '2'), image("maven39", '3'), image("node22", '4'))
            .getBytes(StandardCharsets.UTF_8)));

    /** What a check with the tool jdk21 alone runs in. */
    public static final CheckImage JDK_21 = new CheckImage(BASE, List.of(new ToolBlock("jdk21", image("jdk21", '1'),
            List.of("/opt/spire/tools/jdk/21/bin"), Map.of("JAVA_HOME", "/opt/spire/tools/jdk/21"))));

    /** The shipped catalog has a `jdk21` too, so it cannot stand for a release without one. */
    private static final ToolCatalog NO_TOOLS =
            ToolCatalog.parse(new ByteArrayInputStream("tools: []".getBytes(StandardCharsets.UTF_8)));

    private TestCheckTools() {
    }

    private static String image(String name, char digit) {
        return "registry.invalid/test/" + name + "@sha256:" + String.valueOf(digit).repeat(64);
    }

    /** @param atWork what the run workers at work say; empty is no worker that can make an image */
    static CheckTools with(Set<ToolImages> atWork, boolean isRegistryUsable) {
        CheckTools tools = new CheckTools();
        tools.catalog = CATALOG;
        tools.workers = new RunWorkers() {
            @Override public Set<ToolImages> toolImagesAtWork() {
                return atWork;
            }
        };
        tools.registries = new ImageRegistries() {
            @Override public boolean hasUsable() {
                return isRegistryUsable;
            }
        };
        return tools;
    }

    /** For one test: the tools above can be picked and made. */
    public static void install() {
        QuarkusMock.installMockForType(with(Set.of(ToolImages.LOCAL), false), CheckTools.class);
    }

    /** For the rest of one test: a release that knows none of them any more. */
    public static void installWithoutTools() {
        CheckTools tools = with(Set.of(ToolImages.LOCAL), false);
        tools.catalog = NO_TOOLS;
        QuarkusMock.installMockForType(tools, CheckTools.class);
    }
}
