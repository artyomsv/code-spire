package dev.codespire.revieweval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Which heads a run replays: every head in {@code heads} of each chosen pull request's set file, in pull request order
 * and then review order, leaving out a head whose output already exists, so a stopped run resumes where it stopped
 * (as {@code replay.mjs} does).
 */
public final class HeadSelection {

    /** The characters of a head in an output file name ({@code <pr>-<head7>-<run>.json}). */
    static final int SHORT_SHA = 7;

    /** The replay run number in the file name; one run per tag. */
    static final int RUN = 1;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HeadSelection() {
    }

    /** One pull request's set file, as far as a replay reads it. */
    public record EvalSet(long pr, String baseRefName, String base, List<String> heads) {

        public EvalSet {
            heads = List.copyOf(heads);
            // Every commit goes to git as an argument: a full id only, never something git reads as an option.
            if (!isCommit(base) || !heads.stream().allMatch(HeadSelection::isCommit)) {
                throw new IllegalArgumentException("Set file of #" + pr + " names a base or head that is not "
                        + "a commit id");
            }
        }

        static EvalSet read(Path file) {
            try {
                JsonNode root = MAPPER.readTree(Files.readString(file));
                List<String> heads = new ArrayList<>();
                root.path("heads").forEach(head -> heads.add(head.asText()));
                return new EvalSet(root.path("pr").asLong(), root.path("baseRefName").asText(),
                        root.path("base").asText(), heads);
            } catch (IOException e) {
                throw new UncheckedIOException("Could not read the set file " + file, e);
            }
        }
    }

    /** One head to replay, with its pull request's target branch and base commit. */
    public record EvalHead(long pr, String baseRefName, String base, String head) {

        /** The output file's name: {@code <pr>-<head7>-1.json}, the name score.mjs reads. */
        public String outputName() {
            return pr + "-" + head.substring(0, SHORT_SHA) + "-" + RUN + ".json";
        }
    }

    static boolean isCommit(String value) {
        return value != null && value.matches("[0-9a-f]{40}|[0-9a-f]{64}");
    }

    /** Every set file in {@code setDir}, by pull request number. */
    public static List<EvalSet> readAll(Path setDir) {
        try (Stream<Path> files = Files.list(setDir)) {
            return files.filter(file -> file.getFileName().toString().matches("[0-9]+\\.json"))
                    .map(EvalSet::read).sorted(Comparator.comparingLong(EvalSet::pr)).toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list the set folder " + setDir, e);
        }
    }

    /**
     * The heads to replay.
     *
     * @param only the pull requests asked for; empty means all. One the set does not hold is refused by number.
     * @param done true for a head whose output already exists
     */
    public static List<EvalHead> select(List<EvalSet> sets, Set<Long> only, Predicate<EvalHead> done) {
        Set<Long> unknown = new TreeSet<>(only);
        sets.forEach(set -> unknown.remove(set.pr()));
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("The evaluation set has no pull request " + unknown);
        }
        return sets.stream().filter(set -> only.isEmpty() || only.contains(set.pr()))
                .sorted(Comparator.comparingLong(EvalSet::pr))
                .flatMap(set -> set.heads().stream().map(head -> new EvalHead(set.pr(), set.baseRefName(), set.base(),
                        head)))
                .filter(done.negate()).toList();
    }
}
