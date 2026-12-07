package dev.codespire.revieweval;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The repository the replay reads commits from: the workflow's own checkout, with full history. Only commit objects
 * are read (diff, ls-tree, cat-file), never the working tree, so the checkout of the workflow's branch does not
 * matter. Each command is a fixed list of separate arguments, never a shell line and never a built string: an object
 * id is checked to be one, and a path to stay inside the repository and never read as an option. git's own messages
 * go to the job log.
 */
final class GitRepo {

    /** A full or abbreviated object id: hex only, so git can never read it as an option. */
    private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-f]{7,40}|[0-9a-f]{64}");
    private static final int MAX_PATH = 4096;

    private final Path dir;

    GitRepo(Path dir) {
        this.dir = dir.toAbsolutePath().normalize();
    }

    /** Fetches these commits from {@code origin} by id: a merged pull request's heads need not be on any branch. */
    void fetch(List<String> commits) {
        for (String commit : commits) {
            run(List.of("git", "-C", dir.toString(), "fetch", "--quiet", "--no-tags", "origin", objectId(commit)));
        }
    }

    /** The diff from the merge base of {@code base} and {@code head} to {@code head}, as a pull request diff is. */
    String diff(String base, String head) {
        return run(List.of("git", "-C", dir.toString(), "diff", "--no-color", "--no-ext-diff", "--no-textconv",
                "--find-renames", "--src-prefix=a/", "--dst-prefix=b/", "--merge-base", objectId(base),
                objectId(head)));
    }

    /** {@code git ls-tree -z <commit> -- <path>}: the entry at that path, or nothing when there is none. */
    String entry(String commit, String path) {
        return run(List.of("git", "-C", dir.toString(), "ls-tree", "-z", objectId(commit), "--", path(path)));
    }

    /** {@code git ls-tree -z --name-only <commit> -- <folder>}: the paths directly in that folder. */
    String names(String commit, String folder) {
        return run(List.of("git", "-C", dir.toString(), "ls-tree", "-z", "--name-only", objectId(commit), "--",
                path(folder)));
    }

    /** The text of the blob with this id. */
    String blob(String blobId) {
        return run(List.of("git", "-C", dir.toString(), "cat-file", "blob", objectId(blobId)));
    }

    /** The value when it is an object id; refused otherwise, so it can never reach git as an option or a command. */
    static String objectId(String value) {
        if (value == null || !OBJECT_ID.matcher(value).matches()) {
            throw new IllegalArgumentException("Not a git object id: " + printable(value));
        }
        return value;
    }

    /** The value when it is a relative path that stays inside the repository and cannot be read as an option. */
    String path(String value) {
        boolean usable = value != null && !value.isEmpty() && value.length() <= MAX_PATH && !value.startsWith("-")
                && value.codePoints().noneMatch(Character::isISOControl);
        if (!usable || Path.of(value).isAbsolute() || !dir.resolve(value).normalize().startsWith(dir)) {
            throw new IllegalArgumentException("Not a path inside the repository: " + printable(value));
        }
        return value;
    }

    private static String printable(String value) {
        return value == null ? "null" : value.codePoints().limit(80)
                .collect(StringBuilder::new, (out, c) -> out.appendCodePoint(Character.isISOControl(c) ? '?' : c),
                        StringBuilder::append).toString();
    }

    /** The command's standard output; a non-zero exit is refused with the git subcommand's name. */
    private String run(List<String> command) {
        // No shell; every argument is a literal or a value checked above (hex ids, paths inside the repository).
        // nosemgrep: java.lang.security.audit.command-injection-process-builder.command-injection-process-builder
        ProcessBuilder builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT);
        try {
            Process process = builder.start();
            String out;
            try (InputStream stdout = process.getInputStream()) {
                out = new String(stdout.readAllBytes(), StandardCharsets.UTF_8);
            }
            int exit = process.waitFor();
            if (exit != 0) {
                throw new IllegalStateException("git " + command.get(3) + " exited " + exit);
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not run git", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while running git", e);
        }
    }
}
