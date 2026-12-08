package dev.codespire.revieweval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * One tag holds one reasoning effort. A run resumes a tag by skipping the heads that already have a file, and
 * score.mjs pools a tag's files by tag and run number, so a resumed run at another effort would mix two efforts into
 * one score. The check reads the files already there before any call is made.
 */
final class TagEffort {

    /** A head's replay file, {@code <pr>-<head7>-1.json}; the {@code .matches.json} files beside it are not. */
    private static final Pattern HEAD_FILE = Pattern.compile("[0-9]+-[0-9a-f]{7}-" + HeadSelection.RUN + "\\.json");

    /** {@code replay.path} of an API replay file ({@link ReplayOutput}). */
    private static final String API_PATH = "api";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private TagEffort() {
    }

    /**
     * Refuses the run when a head file already in {@code runsDir} records an effort other than {@code sentEffort}
     * (null: none sent), or records none it can be read by ({@link #recordedEffort}).
     */
    static void refuseMixed(Path runsDir, String sentEffort) {
        for (Path file : headFiles(runsDir)) {
            String recorded = recordedEffort(file);
            if (!Objects.equals(recorded, sentEffort)) {
                throw new IllegalArgumentException(file + " was replayed at reasoning effort " + name(recorded)
                        + " and this run sends " + name(sentEffort) + "; a tag holds one effort, so name a new tag ("
                        + EvalOptions.PREFIX + "TAG)");
            }
        }
    }

    /**
     * The effort a head file records; a recorded null means none was sent. Only an API replay
     * ({@code replay.path} {@code api}) that records {@code replay.reasoningEffort} can be read so. A harness answer
     * has no {@code replay} block, and an API replay written before the field existed sent its catalog's effort of
     * that day, which the file does not name; score.mjs refuses such a tag beside a recorded effort (tagmix.mjs), so a
     * resumed run would buy answers that can never be scored with it. Either refuses the run before any call.
     */
    static String recordedEffort(Path file) {
        JsonNode replay = read(file).path("replay");
        if (!API_PATH.equals(replay.path("path").asText(null))) {
            throw new IllegalArgumentException(file + " is not an API replay (no replay.path \"api\"), so its"
                    + " reasoning effort cannot be established; a tag holds one effort, so name a new tag ("
                    + EvalOptions.PREFIX + "TAG)");
        }
        if (!replay.has("reasoningEffort")) {
            throw new IllegalArgumentException(file + " records no reasoning effort (written before the replay"
                    + " recorded it), so its effort cannot be established; a tag holds one effort, so name a new tag ("
                    + EvalOptions.PREFIX + "TAG)");
        }
        JsonNode effort = replay.get("reasoningEffort");
        return effort.isNull() ? null : effort.asText();
    }

    private static List<Path> headFiles(Path runsDir) {
        if (!Files.isDirectory(runsDir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(runsDir)) {
            return files.filter(file -> HEAD_FILE.matcher(file.getFileName().toString()).matches()).sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list " + runsDir, e);
        }
    }

    private static JsonNode read(Path file) {
        try {
            return MAPPER.readTree(Files.readString(file));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + file, e);
        }
    }

    private static String name(String effort) {
        return effort == null ? "none" : effort;
    }
}
