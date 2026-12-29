package dev.codespire.publisher;

import dev.codespire.workspace.GitCredential;
import dev.codespire.workspace.PublishRepo;
import java.util.Optional;
import org.eclipse.jgit.api.errors.GitAPIException;

record GitReviewRemote(PublishRepo repo, GitCredential credential) implements ReviewPush.Remote {
    public Optional<String> read(String destination) throws GitAPIException {
        return repo.remoteHead(destination, credential);
    }

    public void write(String sha, String destination, String expected) throws GitAPIException {
        repo.pushRef(new PublishRepo.LeasedUpdate(sha, destination, expected), credential);
    }
}
