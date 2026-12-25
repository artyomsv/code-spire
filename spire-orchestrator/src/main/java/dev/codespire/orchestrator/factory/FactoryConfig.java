package dev.codespire.orchestrator.factory;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithName;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * What a dispatched run inherits from the deployment rather than from the request.
 *
 * <p>The agent image is keyed by harness NAME so this module never spells one. Which arms exist is
 * the worker's composition root's business ({@code HarnessRegistry}), and the neutrality scan holds
 * the orchestrator to that — a literal image name here was the first leak it found. A harness with
 * no image configured is refused at dispatch: before a row is written, before a token leaves this
 * service.
 */
@ConfigMapping(prefix = "spire.factory")
public interface FactoryConfig {

    /** Harness name → agent image, e.g. {@code spire.factory.agent-image.codex=spire-agent-codex:latest}. */
    @WithName("agent-image")
    Map<String, String> agentImage();

    /** The value that leaves a harness unconfigured: SmallRye Config refuses an empty map value at startup. */
    String NOT_CONFIGURED = "none";

    /**
     * The harnesses this deployment runs, each with its image: {@link #agentImage()} without the entries set to
     * {@link #NOT_CONFIGURED}, read trimmed and in any case. Every reader asks this, never the raw map, so an opt-in
     * harness left at {@code none} is absent from every list and refused as unconfigured at every door.
     */
    default Map<String, String> configuredAgentImages() {
        return agentImage().entrySet().stream()
                .filter(entry -> !NOT_CONFIGURED.equals(entry.getValue().trim().toLowerCase(Locale.ROOT)))
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /** The wall-clock cap handed to the runtime; the run is cancelled and salvaged when it elapses. */
    @WithName("wall-clock-seconds")
    @WithDefault("1800")
    long wallClockSeconds();

    /**
     * The wall-clock cap of a harness review run (harness reviews, step 4). A review reads; it does not build, so its
     * bound is its own, and it may never exceed {@link #wallClockSeconds()}.
     */
    @WithName("review-wall-clock-seconds")
    @WithDefault("900")
    long reviewWallClockSeconds();

    /**
     * The most a harness review run's wall clock grows to with a large change (review quality increment 6c). At least
     * {@link #reviewWallClockSeconds()}, at most {@link #wallClockSeconds()}, and the run worker's
     * {@code max-wall-clock-seconds} must allow it too.
     */
    @WithName("review-wall-clock-max-seconds")
    @WithDefault("1800")
    long reviewWallClockMaxSeconds();

    /**
     * What {@code /fix} ran with before it became a repository setting (artyomsv/code-spire#625). Only
     * {@link FixSwitchUpgrade} may read it: the first start switches repositories on from it, and every start warns while
     * either value is set. A fix runs on the repository's build setup.
     *
     * <p>For one release only. Remove it with {@link FixSwitchUpgrade} in the release after.
     */
    Fix fix();

    interface Fix {

        Optional<String> harness();

        Optional<String> model();
    }
}
