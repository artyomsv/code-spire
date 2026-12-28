package dev.codespire.workspace;

import org.eclipse.jgit.api.GitCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.JGitInternalException;
import org.eclipse.jgit.api.errors.TransportException;

/** JGit can include the remote URL, refs and server text anywhere in its exception chain. */
final class ForgeCall {
    private ForgeCall() {}

    static <T> T run(GitCommand<T> command) throws GitAPIException {
        try {
            return command.call();
        } catch (GitAPIException | JGitInternalException failure) {
            throw new TransportException("The forge operation failed", null);
        }
    }
}
