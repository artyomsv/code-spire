package dev.codespire.llm;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Which changed files are documents, and which of them a cut review diff packs last.
 *
 * <p>A document is prose or a generated listing: Markdown and other text formats, a licence or notice, or a lock file.
 * Git orders a diff by path, so {@code docs/}, {@code CLAUDE.md} and specifications sit ahead of most code; a large one
 * used the budget first and pushed code out. Measured offline on 129 issue anchors of 12 pull requests (2026-12-09),
 * packing documents over {@link #LATE_DOC_TOKENS} last reached 97, against 78 for path order and 95 for every document
 * last. The bound is that measured choice, not a law.
 */
final class DocFiles {

    /** A document whose rendered diff is estimated above this many tokens is packed after every other file. */
    static final int LATE_DOC_TOKENS = 2_000;

    /** Document extensions, matched without regard to case. */
    private static final Set<String> DOC_EXTENSIONS = Set.of("md", "mdx", "adoc", "rst", "txt");

    /** File name prefixes of a licence or a notice, matched as written. */
    private static final Pattern LICENSE_NAME = Pattern.compile("^(LICENSE|NOTICE).*");

    /** Lock files, by file name: any {@code *.lock}, and the npm and pnpm ones. */
    private static final Pattern LOCK_NAME = Pattern.compile("^(package-lock\\.json|pnpm-lock\\.yaml|.+\\.lock)$");

    private DocFiles() {
    }

    /** Whether a changed path is a document. */
    static boolean isDoc(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return DOC_EXTENSIONS.contains(extension) || LICENSE_NAME.matcher(name).matches()
                || LOCK_NAME.matcher(name).matches();
    }

    /** Whether a file is a document whose rendered diff of {@code tokens} estimated tokens is packed last. */
    static boolean isLateDoc(String path, int tokens) {
        return tokens >= LATE_DOC_TOKENS && isDoc(path);
    }
}
