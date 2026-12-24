package dev.codespire.orchestrator.factory;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The agent images an operator lists beside each harness's own one, by name: the same agent with a toolchain added, so
 * that a build can compile what it writes and its checks can run (artyomsv/code-spire#634).
 *
 * <p>A repository picks a NAME. The image reference comes from the deployment only: a reference typed in the dashboard
 * would let an administrator of the dashboard run any image beside the factory's credentials.
 *
 * <p>One setting, {@code spire.factory-toolchain-images}, holds {@code harness/name=image} entries separated by commas.
 * It is one string, and not a map of properties, because a property name made from an environment variable loses the
 * difference between {@code -} and {@code _}, and because an empty value must mean "none".
 */
@ApplicationScoped
public class ToolchainImages {

    private static final Logger LOG = Logger.getLogger(ToolchainImages.class);

    static final String VARIABLE = "SPIRE_FACTORY_TOOLCHAIN_IMAGES";

    /** The refusal of a name this deployment does not list for the harness. */
    public static final String UNCONFIGURED = "toolchain_unconfigured";

    /** An image reference holds none of these separators, so the split is unambiguous. */
    private static final Pattern ENTRY = Pattern.compile("([a-z][a-z0-9_-]{0,22})/([a-z][a-z0-9-]{0,39})=([^\\s,=]+)");

    @ConfigProperty(name = "spire.factory-toolchain-images")
    Optional<String> configured = Optional.empty();

    @Inject
    FactoryConfig config;

    /** Read at startup, so a malformed list stops the start instead of the first build. */
    void onStart(@Observes StartupEvent event) {
        for (HarnessImage image : parse(configured.orElse("")).keySet()) {
            if (!config.configuredAgentImages().containsKey(image.harness())) {
                LOG.warnf("%s lists %s, but this deployment has no agent image for that harness, so nobody can choose it",
                        VARIABLE, image.key());
            }
        }
    }

    /** Every listed image, by its name. */
    Map<HarnessImage, String> all() {
        return parse(configured.orElse(""));
    }

    /** The names a build setup may choose for this harness, in order. */
    public List<String> namesFor(String harness) {
        return all().keySet().stream().filter(image -> image.harness().equals(harness)).map(HarnessImage::toolchain)
                .sorted().toList();
    }

    static Map<HarnessImage, String> parse(String text) {
        Map<HarnessImage, String> images = new TreeMap<>(Comparator.comparing(HarnessImage::key));
        int position = 0;
        for (String entry : text.split(",")) {
            position++;
            if (entry.isBlank()) continue;
            Matcher read = ENTRY.matcher(entry.strip());
            if (!read.matches()) {
                // By its position, never its text: a pasted registry address can hold a credential, and this is logged.
                throw new IllegalStateException(VARIABLE + ": entry " + position + " cannot be read. Each entry is harness/name=image, "
                        + "with a name of lower-case letters, digits and '-' that starts with a letter; commas separate entries.");
            }
            if (images.put(new HarnessImage(read.group(1), read.group(2)), read.group(3)) != null) {
                throw new IllegalStateException(VARIABLE + " lists " + read.group(1) + "/" + read.group(2) + " twice.");
            }
        }
        return Collections.unmodifiableMap(images);
    }
}
