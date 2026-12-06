package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.review.RuleFileHeader;
import dev.codespire.contract.scm.RepoRef;
import org.jboss.logging.Logger;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Reads a repository's rule files from the pull request's TARGET branch (review quality increment 4a, design §2):
 * {@code .codespire}, and each {@code .codespire.d/*.md} whose header selects it for the changed paths.
 *
 * <p>Never fails the review: rules are enrichment. But nothing is dropped silently either. A file over a limit, a
 * file or folder the forge did not return, and a file whose name carries control characters are each named, as a
 * {@link RuleFile#notDelivered} entry the review lists. Only an absent file or folder (a 404) is no file at all. The
 * limits bound the event that carries the text (Kafka's 1 MB message, shared with {@code CodeReferences}) and the
 * forge calls made before every review.
 */
final class RepoRuleFiles {

    private static final Logger LOG = Logger.getLogger(RepoRuleFiles.class);

    /** Files read from {@code .codespire.d/}, in name order; the rest are named, not read. */
    static final int MAX_RULE_FILES = 20;

    /** One file's size limit, in UTF-8 bytes. */
    static final int MAX_RULE_FILE_BYTES = 32 * 1024;

    /** All delivered files together, in UTF-8 bytes. */
    static final int MAX_RULE_BYTES = 128 * 1024;

    /**
     * Repository agents read for one review, in name order: the most the General setting may run. The setting's own
     * cap is applied by the worker once, before any prompt is built ({@code AgentCap}); the built-ins are not counted.
     */
    static final int MAX_REPO_AGENTS_READ = ReviewAgents.MAX_REPO_AGENTS_LIMIT;

    private static final String FOLDER_PREFIX = RuleFile.FOLDER + "/";

    private RepoRuleFiles() {
    }

    /** A folder listing: the Markdown files in name order, or the reason it could not be read. */
    private record Listing(List<String> files, String failure) {
    }

    /**
     * The rule files for one review, in budget order: {@code blocking} files by name, then {@code .codespire}, then
     * the other selected files by name, then the selected repository agents by name, then the files that were not
     * delivered or agents that do not run. Empty when there is no target branch.
     *
     * @param changedPaths  the diff's paths; a file whose header selects none of them is not loaded
     * @param diffTruncated true when the diff lists only part of the change: every file is then selected, because a
     *                      rule for an unlisted path must not be missed
     */
    static List<RuleFile> read(DiffSource source, RepoRef repo, String branch, Collection<String> changedPaths,
                               boolean diffTruncated) {
        if (branch == null || branch.isBlank()) {
            return List.of();
        }
        Selection selection = new Selection(changedPaths, diffTruncated);
        selection.main(readOne(source, repo, branch, RuleFile.MAIN));
        Listing listing = list(source, repo, branch);
        if (listing.failure() != null) {
            selection.notDelivered.add(RuleFile.notDelivered(FOLDER_PREFIX, listing.failure()));
        }
        for (int i = 0; i < listing.files().size(); i++) {
            String name = listing.files().get(i);
            if (i >= MAX_RULE_FILES) {
                selection.notDelivered.add(RuleFile.notDelivered(name,
                        "not read: only the first " + MAX_RULE_FILES + " files of " + FOLDER_PREFIX + " are read"));
            } else if (hasControlCharacters(name)) {
                selection.notDelivered.add(RuleFile.notDelivered(printable(name),
                        "not read: its name has control characters"));
            } else {
                selection.folderFile(readOne(source, repo, branch, name));
            }
        }
        List<RuleFile> result = selection.result();
        LOG.debugf("Rule files from %s@%s: %s", repo.full(), branch, result);
        return result;
    }

    /** The files as they are read, sorted into the budget order. */
    private static final class Selection {

        private final Collection<String> changedPaths;
        private final boolean diffTruncated;
        private final List<RuleFile> blocking = new ArrayList<>();
        private final List<RuleFile> others = new ArrayList<>();
        private final List<RuleFile> notDelivered = new ArrayList<>();
        private final List<RuleFile> agents = new ArrayList<>();
        private RuleFile main;

        Selection(Collection<String> changedPaths, boolean diffTruncated) {
            this.changedPaths = changedPaths;
            this.diffTruncated = diffTruncated;
        }

        void main(RuleFile file) {
            if (file != null && file.delivered()) {
                main = file;
            } else if (file != null) {
                notDelivered.add(file);
            }
        }

        void folderFile(RuleFile file) {
            if (file == null) {
                return;
            }
            if (!file.delivered()) {
                notDelivered.add(file);
                return;
            }
            // Classified before the rule header is read: an agent file is never a rule (review agents, spec §1).
            String kind = RuleFileHeader.declaredKind(file.text());
            if ("agent".equals(kind)) {
                agents.add(file);
                return;
            }
            if (kind != null) {
                notDelivered.add(RuleFile.notDelivered(file.name(),
                        "not read: the header kind \"" + kind + "\" is unknown (only agent is read)"));
                return;
            }
            RuleFileHeader header = file.header();
            if (header.malformed() == null && !diffTruncated && !header.matchesAny(changedPaths)) {
                return;
            }
            (header.blocking() ? blocking : others).add(file);
        }

        List<RuleFile> result() {
            List<RuleFile> ordered = new ArrayList<>(blocking);
            if (main != null) {
                ordered.add(main);
            }
            ordered.addAll(others);
            ordered.addAll(selectedAgents());
            List<RuleFile> kept = withinTotal(ordered);
            kept.addAll(notDelivered);
            return kept;
        }

        /**
         * The agents that run, in the order of their declared names (not their file names, so renaming a file never
         * swaps a reviewer), after the rules in the budget; each one that does not run is named. Unlike a rule file,
         * an agent is not selected by a truncated diff: it would multiply what a review runs.
         */
        private List<RuleFile> selectedAgents() {
            List<Candidate> candidates = agents.stream()
                    .map(file -> new Candidate(file, RepoAgent.parse(file.name(), file.text())))
                    .sorted(Candidate.BY_DECLARED_NAME).toList();
            Map<String, Long> names = candidates.stream().filter(c -> c.agent().malformed() == null)
                    .collect(Collectors.groupingBy(c -> c.agent().name(), Collectors.counting()));
            List<RuleFile> selected = new ArrayList<>();
            for (Candidate candidate : candidates) {
                String skipped = skipReason(candidate.agent(), names, selected.size());
                if (skipped == null) {
                    selected.add(candidate.file());
                } else {
                    notDelivered.add(RuleFile.notDelivered(candidate.file().name(), skipped));
                }
            }
            return selected;
        }

        /** Why an agent does not run, or null when it runs; {@code running} agents were already selected. */
        private String skipReason(RepoAgent agent, Map<String, Long> names, int running) {
            if (agent.malformed() != null) {
                return "not run: its agent header could not be read (" + agent.malformed() + ")";
            }
            if (names.get(agent.name()) > 1) {
                return "not run: another agent file has the name " + agent.name();
            }
            if (!agent.matchesAny(changedPaths)) {
                return "not run: its paths match no changed file";
            }
            return running >= MAX_REPO_AGENTS_READ
                    ? "not read: at most " + MAX_REPO_AGENTS_READ + " repository agents are read" : null;
        }
    }

    /** An agent file and what its header declares. */
    private record Candidate(RuleFile file, RepoAgent agent) {

        /** By declared name; a file whose header cannot be read has none, and sorts first by its file name. */
        static final Comparator<Candidate> BY_DECLARED_NAME = Comparator
                .comparing((Candidate c) -> c.agent().malformed() == null ? c.agent().name() : "",
                        Comparator.naturalOrder())
                .thenComparing(c -> c.file().name());
    }

    /** The delivered files in order while they fit {@link #MAX_RULE_BYTES}; each one after that is named only. */
    private static List<RuleFile> withinTotal(List<RuleFile> ordered) {
        List<RuleFile> kept = new ArrayList<>();
        long total = 0;
        for (RuleFile file : ordered) {
            int bytes = bytes(file.text());
            if (total + bytes > MAX_RULE_BYTES) {
                kept.add(RuleFile.notDelivered(file.name(), "not read: the rule files read for one review are at most "
                        + MAX_RULE_BYTES / 1024 + " KiB together"));
                continue;
            }
            total += bytes;
            kept.add(file);
        }
        return kept;
    }

    /** The Markdown files directly in {@code .codespire.d/}, by name, or why the folder could not be listed. */
    private static Listing list(DiffSource source, RepoRef repo, String branch) {
        List<String> files;
        try {
            files = source.listFilesOnBranch(repo, branch, RuleFile.FOLDER);
        } catch (RuntimeException e) {
            LOG.infof("%s/ not listed for %s@%s: %s", RuleFile.FOLDER, repo.full(), branch, e.getMessage());
            return new Listing(List.of(), "not read: the forge did not list the folder (" + reason(e) + ")");
        }
        return new Listing(files.stream()
                .filter(path -> path.startsWith(FOLDER_PREFIX) && path.indexOf('/', FOLDER_PREFIX.length()) < 0)
                .filter(path -> path.toLowerCase(Locale.ROOT).endsWith(".md"))
                .distinct()
                .sorted(Comparator.naturalOrder())
                .toList(), null);
    }

    /**
     * The file; a not-delivered entry when it is over the size limit or the forge failed to return it; null only when
     * it is absent (the forge's 404) or empty.
     */
    private static RuleFile readOne(DiffSource source, RepoRef repo, String branch, String name) {
        String text;
        try {
            text = source.fetchTextFileOnBranch(repo, branch, name);
        } catch (RuntimeException e) {
            LOG.infof("Rule file %s not read on %s@%s: %s", name, repo.full(), branch, e.getMessage());
            return RuleFile.notDelivered(name, "not read: the forge did not return it (" + reason(e) + ")");
        }
        if (text == null || text.isBlank()) {
            return null;
        }
        if (bytes(text) > MAX_RULE_FILE_BYTES) {
            return RuleFile.notDelivered(name, "not read: a rule file is at most " + MAX_RULE_FILE_BYTES / 1024 + " KiB");
        }
        return RuleFile.of(name, text);
    }

    /** The failure's kind only: a message may carry a response body, and the note is posted on the pull request. */
    private static String reason(RuntimeException e) {
        return e.getClass().getSimpleName();
    }

    private static boolean hasControlCharacters(String name) {
        return name.codePoints().anyMatch(RepoRuleFiles::isControl);
    }

    /**
     * A character that can break a line or reorder text where the name is shown: C0 and C1 controls, the line and
     * paragraph separators (U+2028, U+2029), and format characters such as the bidirectional overrides.
     */
    private static boolean isControl(int codePoint) {
        int type = Character.getType(codePoint);
        return Character.isISOControl(codePoint) || type == Character.FORMAT || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR;
    }

    private static String printable(String name) {
        StringBuilder out = new StringBuilder();
        name.codePoints().forEach(c -> out.appendCodePoint(isControl(c) ? '?' : c));
        return out.toString();
    }

    private static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
