package dev.codespire.revieweval;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The repository the replay reads commits from: the workflow's own checkout, with full history. Only commit objects
 * are read (diff, show, ls-tree), never the working tree, so the checkout of the workflow's branch does not matter.
 * Every argument is passed as its own word, never through a shell. git's own messages go to the job log.
 */
final class GitRepo {

    private final Path dir;

    GitRepo(Path dir) {
        this.dir = dir;
    }

    /** Fetches these commits from {@code origin} by id: a merged pull request's heads need not be on any branch. */
    void fetch(List<String> commits) {
        List<String> args = new ArrayList<>(List.of("fetch", "--quiet", "--no-tags", "origin"));
        args.addAll(commits);
        run(args);
    }

    /** {@code git <args>}'s standard output; a non-zero exit is refused with the command's first words. */
    String run(List<String> args) {
        List<String> command = new ArrayList<>(List.of("git", "-C", dir.toString()));
        command.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT);
        try {
            Process process = builder.start();
            String out;
            try (InputStream stdout = process.getInputStream()) {
                out = new String(stdout.readAllBytes(), StandardCharsets.UTF_8);
            }
            int exit = process.waitFor();
            if (exit != 0) {
                throw new IllegalStateException("git " + String.join(" ", args.subList(0, Math.min(2, args.size())))
                        + " exited " + exit);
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
