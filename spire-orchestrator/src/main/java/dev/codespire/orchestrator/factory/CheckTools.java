package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.checktools.Tool;
import dev.codespire.checktools.ToolCatalog;
import dev.codespire.checktools.ToolChoice;
import dev.codespire.checktools.ToolKind;
import dev.codespire.contract.event.ToolImages;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.VerifyCommands;
import dev.codespire.orchestrator.imageregistry.ImageRegistries;
import dev.codespire.orchestrator.work.RunWorkers;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The tools that a build setup picks for each check command: what a person can pick, what a save accepts, and the images
 * that a preparation binds.
 *
 * <p>A setup keeps the ids. Only a preparation has digests, so an approved check runs the bytes that were approved, also
 * after a release that rebuilt a tool. An id that the catalog does not know is refused by name; the check never falls back to
 * the agent image.
 */
@ApplicationScoped
public class CheckTools {

    /** In front of every refusal of a list: {@code verify_tools:<number of the check>:<reason of ToolChoice>}. */
    private static final String REFUSED = "verify_tools:";

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Whether the images of checks with tools can be made now. */
    public enum Readiness {
        READY,
        /** A run worker needs a registry to save them in, and none is selected or its login cannot be used. */
        REGISTRY_REQUIRED,
        /** No run worker that takes builds now can make one: none is up, or each is of an older version. */
        NO_WORKER
    }

    /**
     * One tool as the picker shows it. It has no image reference.
     *
     * @param name the short name, as every screen shows it; {@code label} has the full version
     * @param fault null, or a sentence about a security fault
     */
    public record ToolOffer(String id, String name, String label, String group, ToolKind kind, Set<ToolKind> needs, String fault) {
    }

    /** The commands that a save stores, and the tools of each one in the same order. */
    record Checks(List<String> commands, List<List<String>> tools) {
    }

    /** A test brings its own. A tool is in it only with the digest of its image, so one that is not published is not here. */
    ToolCatalog catalog = ToolCatalog.shipped();

    @Inject
    RunWorkers workers;

    @Inject
    ImageRegistries registries;

    public List<ToolOffer> offers() {
        return catalog.tools().stream().map(tool -> new ToolOffer(tool.id(), tool.name(), tool.label(), tool.group(),
                tool.kind(), tool.needs(), tool.fault())).toList();
    }

    /**
     * The short names of these tools, by id. An id that this release does not know is not in it, and a screen shows the id.
     * A name is true for an older build of the tool too, so it may stand beside an image that was bound before this release.
     */
    public Map<String, String> names(Stream<String> ids) {
        return ids.distinct().flatMap(id -> catalog.find(id).stream()).collect(Collectors.toMap(Tool::id, Tool::name));
    }

    public Readiness readiness() {
        Set<ToolImages> atWork = workers.toolImagesAtWork();
        if (atWork.isEmpty()) {
            return Readiness.NO_WORKER;
        }
        return atWork.contains(ToolImages.REGISTRY_REQUIRED) && !registries.hasUsable() ? Readiness.REGISTRY_REQUIRED
                : Readiness.READY;
    }

    /** Why a build of this setup cannot have its checks, or empty. A release can know fewer tools than the one that saved it. */
    public Optional<String> refusal(BuildDefaults.Defaults setup) {
        return refusal(setup.verifyTools());
    }

    /** Whether {@link #refusal} gave this reason. */
    public static boolean isRefusal(String reason) {
        return reason.startsWith(REFUSED);
    }

    /**
     * The image of each check, in the order of the commands; empty when no check has tools. Ask {@link #refusal} first: a
     * refused setup has no images, and the exception names no tool.
     */
    public List<CheckImage> images(BuildDefaults.Defaults setup) {
        return hasTools(setup.verifyTools())
                ? setup.verifyTools().stream().map(ids -> ToolChoice.image(catalog, ids)).toList() : List.of();
    }

    /** What a save stores. Blank lines are dropped with their tools. */
    Checks toStore(BuildDefaults.Input input, BuildDefaults.Defaults stored) {
        List<String> typed = input.verifyCommands() == null ? List.of() : input.verifyCommands();
        Checks checks = input.verifyTools() == null ? withKeptTools(typed, stored) : withoutBlanks(typed, input.verifyTools());
        if (!VerifyCommands.valid(checks.commands())) {
            throw new BuildDefaults.Refused("verify_command_invalid");
        }
        // Any other text is refused without being repeated.
        if (!checks.tools().stream().flatMap(List::stream).allMatch(ToolCatalog::isId)) {
            throw new BuildDefaults.Refused("verify_tools_invalid");
        }
        refusal(checks.tools()).ifPresent(reason -> {
            throw new BuildDefaults.Refused(reason);
        });
        if (hasTools(checks.tools()) && readiness() == Readiness.REGISTRY_REQUIRED) {
            throw new BuildDefaults.Refused("image_registry_required");
        }
        return checks;
    }

    /** A caller that does not know the tools. With other commands nobody can say which tools belong to which one. */
    private static Checks withKeptTools(List<String> typed, BuildDefaults.Defaults stored) {
        List<String> commands = withoutBlanks(typed, noTools(typed)).commands();
        if (commands.equals(stored.verifyCommands())) {
            return new Checks(commands, stored.verifyTools());
        }
        if (hasTools(stored.verifyTools())) {
            throw new BuildDefaults.Refused("verify_tools_required");
        }
        return new Checks(commands, noTools(commands));
    }

    /** A blank command would run {@code sh -c ''}, exit 0 and pass. */
    private static Checks withoutBlanks(List<String> typed, List<List<String>> tools) {
        if (typed.size() != tools.size()) {
            throw new BuildDefaults.Refused("verify_tools_mismatch");
        }
        List<String> commands = new ArrayList<>();
        List<List<String>> kept = new ArrayList<>();
        for (int index = 0; index < typed.size(); index++) {
            if (typed.get(index) != null && !typed.get(index).isBlank()) {
                commands.add(typed.get(index).strip());
                kept.add(tools.get(index) == null ? List.of() : tools.get(index));
            }
        }
        return new Checks(commands, kept);
    }

    private Optional<String> refusal(List<List<String>> tools) {
        for (int index = 0; index < tools.size(); index++) {
            Optional<String> reason = ToolChoice.refusal(catalog, tools.get(index));
            if (reason.isPresent()) {
                return Optional.of(REFUSED + (index + 1) + ":" + reason.orElseThrow());
            }
        }
        return Optional.empty();
    }

    private static boolean hasTools(List<List<String>> tools) {
        return tools.stream().anyMatch(ids -> !ids.isEmpty());
    }

    static List<List<String>> noTools(List<String> commands) {
        return Collections.nCopies(commands.size(), List.of());
    }

    /** The column {@code verify_tools}. No tools at all is the value that a setup from before the tools has. */
    static String column(List<List<String>> tools) {
        try {
            return hasTools(tools) ? JSON.writeValueAsString(tools) : "[]";
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("The tools of a build setup could not be written", impossible);
        }
    }

    static List<List<String>> ofColumn(String json) {
        try {
            return JSON.readValue(json, new TypeReference<List<List<String>>>() { });
        } catch (JsonProcessingException broken) {
            throw new IllegalStateException("The saved tools of a build setup could not be read", broken);
        }
    }
}
