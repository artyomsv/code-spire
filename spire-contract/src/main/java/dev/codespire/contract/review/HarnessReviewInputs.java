package dev.codespire.contract.review;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * The files a harness review's agent reads at {@code /inputs} (harness reviews, step 6): {@code context.md} and, on a
 * re-review, {@code prior-findings.md}. Plain text on the bus, as findings already are (ADR-014); never a diff
 * (ADR-011). Its {@code toString} prints names and byte counts, never text.
 */
public record HarnessReviewInputs(List<InputFile> files) {

    /**
     * The total UTF-8 bytes of every file's text: the context (128 KiB), the prior findings (96 KiB), the rule files
     * (96 KiB, increment 4a) and the decided findings (32 KiB). Far under Kafka's 1 MB message and the Kubernetes arm's
     * 768 KiB Secret.
     */
    public static final int MAX_BYTES = 352 * 1024;

    /** The name prefix of each repository rule file ({@code rules-<name>.md}); flat, as every input name is. */
    public static final String RULES_PREFIX = "rules-";

    /**
     * The name prefix of each repository agent ({@code agents-<name>.md}, review agents, spec §1): its locked lead, then
     * its instructions. The orchestrator adds the agent lines to the prompt only when a prepared review has one.
     */
    public static final String AGENTS_PREFIX = "agents-";

    public static final String CONTEXT = "context.md";

    public static final String PRIOR_FINDINGS = "prior-findings.md";

    /**
     * A separate agent run's list of the findings already reported on a re-review (review agents, increment 3): never
     * report one again. Only the lead run judges them, from {@link #PRIOR_FINDINGS}.
     */
    public static final String REPORTED_FINDINGS = "reported-findings.md";

    /**
     * The pull request's closed findings (declined with a reason, fixed, or no longer applying), on any later review:
     * never report one again, and give it no verdict. The orchestrator adds its rule only when the file is there.
     */
    public static final String DECIDED_FINDINGS = "decided-findings.md";

    /** A reply's only input (harness reviews, step 7): the thread, its anchor and the review's other findings. */
    public static final String THREAD = "thread.md";

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]*\\.md");

    public static final HarnessReviewInputs NONE = new HarnessReviewInputs(List.of());

    public HarnessReviewInputs {
        files = List.copyOf(Objects.requireNonNull(files, "files"));
        Set<String> names = new HashSet<>();
        long total = 0;
        for (InputFile file : files) {
            if (!names.add(file.name())) throw new IllegalArgumentException("Two input files are named " + file.name());
            total += file.bytes();
        }
        if (total > MAX_BYTES) {
            throw new IllegalArgumentException("Inputs of " + total + " bytes exceed the cap of " + MAX_BYTES);
        }
    }

    /** One file: a plain Markdown name, so it can name no other directory, and its text. */
    public record InputFile(String name, String text) {

        public InputFile {
            if (name == null || !NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("An input file needs a plain Markdown name, not " + name);
            }
            Objects.requireNonNull(text, "text");
        }

        /** The UTF-8 bytes of the text. */
        public int bytes() {
            return text.getBytes(StandardCharsets.UTF_8).length;
        }

        @Override
        public String toString() {
            return name + "=" + bytes() + " bytes";
        }
    }

    /** The names of the repository agent files, in order; empty when the review runs no repository agent. */
    public List<String> agentFiles() {
        return files.stream().map(InputFile::name).filter(name -> name.startsWith(AGENTS_PREFIX)).toList();
    }

    /** True when a file of this name is among the inputs. */
    public boolean has(String name) {
        return files.stream().anyMatch(file -> file.name().equals(name));
    }

    /** Every file's text by its name, in order. */
    public Map<String, String> asMap() {
        Map<String, String> map = new LinkedHashMap<>();
        for (InputFile file : files) {
            map.put(file.name(), file.text());
        }
        return Collections.unmodifiableMap(map);
    }

    @Override
    public String toString() {
        StringJoiner printed = new StringJoiner(", ", "HarnessReviewInputs[", "]");
        for (InputFile file : files) {
            printed.add(file.toString());
        }
        return printed.toString();
    }
}
