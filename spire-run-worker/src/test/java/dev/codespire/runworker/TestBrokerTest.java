package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.source.yaml.YamlConfigSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The tests of this module say what the messaging library and the broker do together, so the broker must be the shipped one. */
class TestBrokerTest {

    private static final Pattern BROKER = Pattern.compile("(?m)^\\s*image: (redpandadata/redpanda:\\S+)\\s*$");

    private static final String DEV_SERVICE = "%test.quarkus.kafka.devservices.";

    /** Only the file: a variable of the machine must not answer for it. */
    private static SmallRyeConfig shipped() throws IOException {
        return new SmallRyeConfigBuilder()
                .withSources(new YamlConfigSource(TestBrokerTest.class.getResource("/application.yml"))).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"deploy/helm/spire/values.yaml", "deploy/compose.yml", "deploy/compose.ghcr.yml"})
    void theTestsRunOnTheBrokerThatIsShipped(String file) throws IOException {
        Path shippedIn = TestImages.repoRoot().resolve(file);
        List<String> images = BROKER.matcher(Files.readString(shippedIn)).results().map(TestBrokerTest::image).toList();

        assertEquals(List.of(shipped().getValue(DEV_SERVICE + "image-name", String.class)), images);
    }

    /** With another provider the image name would start a broker of that kind, or none. */
    @Test
    void theDevServiceStartsIt() throws IOException {
        assertEquals("redpanda", shipped().getValue(DEV_SERVICE + "provider", String.class));
    }

    private static String image(MatchResult found) {
        return found.group(1);
    }
}
