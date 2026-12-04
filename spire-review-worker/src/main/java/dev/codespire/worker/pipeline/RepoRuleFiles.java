package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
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

/**
 * Reads a repository's rule files from the pull request's TARGET branch (review quality increment 4a, design §2):
 * {@code .codespire}, and each {@code .codespire.d/*.md} whose header selects it for the changed paths.
 *
 * <p>Never fails the review: rules are enrichment, so a folder or file that cannot be read is logged and left out.
 * A file that exists but is over a limit is still named, as a {@link RuleFile#notDelivered} entry, so the review can
 * say so instead of dropping it silently. The limits bound the event that carries the text (Kafka's 1 MB message,
 * shared with {@code CodeReferences}) and the forge calls made before every review.
 */
final class RepoRuleFiles {

    private static final Logger LOG = Logger.getLogger(RepoRuleFiles.class);

    /** Files read from {@code .codespire.d/}, in name order; the rest are named, not read. */
    static final int MAX_RULE_FILES = 20;

    /** One file's size limit, in UTF-8 bytes. */
    static final int MAX_RULE_FILE_BYTES = 32 * 1024;

    /** All delivered files together, in UTF-8 bytes. */
    static final int MAX_RULE_BYTES = 128 * 1024;

    private static final String FOLDER_PREFIX = RuleFile.FOLDER + "/";

    private RepoRuleFiles() {
    }

    /**
     * The rule files for one review, in budget order: {@code blocking} files by name, then {@code .codespire}, then
     * the other selected files by name, then the files that were not delivered. Empty when there is no target branch.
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
        List<RuleFile> blocking = new ArrayList<>();
        List<RuleFile> others = new ArrayList<>();
        List<RuleFile> notDelivered = new ArrayList<>();
        RuleFile main = readOne(source, repo, branch, RuleFile.MAIN);
        if (main != null && !main.delivered()) {
            notDelivered.add(main);
        }
        List<String> listed = list(source, repo, branch);
        for (int i = 0; i < listed.size(); i++) {
            String name = listed.get(i);
            if (i >= MAX_RULE_FILES) {
                notDelivered.add(RuleFile.notDelivered(name,
                        "not read: only the first " + MAX_RULE_FILES + " files of " + RuleFile.FOLDER + "/ are read"));
                continue;
            }
            RuleFile file = readOne(source, repo, branch, name);
            if (file == null) {
                continue;
            }
            if (!file.delivered()) {
                notDelivered.add(file);
                continue;
            }
            RuleFileHeader header = file.header();
            if (header.malformed() == null && !diffTruncated && !header.matchesAny(changedPaths)) {
                continue;
            }
            (header.blocking() ? blocking : others).add(file);
        }
        List<RuleFile> ordered = new ArrayList<>(blocking);
        if (main != null && main.delivered()) {
            ordered.add(main);
        }
        ordered.addAll(others);
        List<RuleFile> result = withinTotal(ordered);
        result.addAll(notDelivered);
        LOG.debugf("Rule files from %s@%s: %s", repo.full(), branch, result);
        return result;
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

    /** The Markdown files directly in {@code .codespire.d/}, by name; none when it cannot be listed. */
    private static List<String> list(DiffSource source, RepoRef repo, String branch) {
        List<String> files;
        try {
            files = source.listFilesOnBranch(repo, branch, RuleFile.FOLDER);
        } catch (RuntimeException e) {
            LOG.debugf("No %s/ listing for %s@%s: %s", RuleFile.FOLDER, repo.full(), branch, e.getMessage());
            return List.of();
        }
        return files.stream()
                .filter(path -> path.startsWith(FOLDER_PREFIX) && path.indexOf('/', FOLDER_PREFIX.length()) < 0)
                .filter(path -> path.toLowerCase(Locale.ROOT).endsWith(".md"))
                .distinct()
                .sorted(Comparator.naturalOrder())
                .toList();
    }

    /** The file, a not-delivered entry when it is over the size limit, or null when it is absent or unreadable. */
    private static RuleFile readOne(DiffSource source, RepoRef repo, String branch, String name) {
        String text;
        try {
            text = source.fetchTextFileOnBranch(repo, branch, name);
        } catch (RuntimeException e) {
            LOG.debugf("Rule file %s unreadable on %s@%s: %s", name, repo.full(), branch, e.getMessage());
            return null;
        }
        if (text == null || text.isBlank()) {
            return null;
        }
        if (bytes(text) > MAX_RULE_FILE_BYTES) {
            return RuleFile.notDelivered(name, "not read: a rule file is at most " + MAX_RULE_FILE_BYTES / 1024 + " KiB");
        }
        return RuleFile.of(name, text);
    }

    private static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
