package dev.codespire.workspace;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.EmptyProgressMonitor;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.TagOpt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Finds the one bundle that is enough to rebuild a finished build from the forge's own commits. A bundle's header names a
 * head whether or not its objects are there, so each candidate is fetched into a repository that has nothing but what the
 * forge sent: no object of another bundle can stand in for one that is missing.
 *
 * <p>It is made before the first bundle is read, because from then on the publisher's clone holds the agent's objects too.
 */
public final class BundleProof implements AutoCloseable {

    private static final String BASE_REF = "refs/heads/spire-base";

    private static final String PROOF_REF = "refs/spire/proof";

    private final Path directory;

    private final Path forgeObjects;

    private final String baseCommit;

    private BundleProof(Path directory, String baseCommit) {
        this.directory = directory;
        this.forgeObjects = directory.resolve("forge");
        this.baseCommit = baseCommit;
    }

    /** @param clone fresh from the forge: no bundle was fetched into it yet */
    public static BundleProof beforeAnyBundle(PublishRepo clone, String baseCommit) throws IOException {
        BundleProof proof = new BundleProof(Files.createTempDirectory("spire-proof-"), baseCommit);
        link(clone.path().resolve("objects"), proof.forgeObjects);
        return proof;
    }

    /**
     * @param handoff  the directory the agent wrote its bundles to
     * @param head     the commit to rebuild
     * @param maxBytes a longer bundle is passed over
     * @param time     asked while the bundles are read
     */
    public record Question(Path handoff, String head, long maxBytes, TimeLimit time) {
    }

    /**
     * @return the SHA-256 of the newest bundle that rebuilds the head alone; empty when none does
     * @throws IOException when the time is over, or the handoff cannot be listed
     */
    public Optional<String> digestOfOneThatRebuilds(Question asked) throws IOException {
        for (Path bundle : CheckpointBundles.newestFirst(asked.handoff())) {
            asked.time().check();
            try {
                Path copy = BundleCopy.into(directory, bundle, new BundleCopy.Limits(asked.maxBytes(), asked.time()));
                Ref offered = BundleCopy.soleRef(copy);
                if (asked.head().equals(offered.getObjectId().name()) && isRebuilt(copy, offered, asked.time())) {
                    return Optional.of(BundleCopy.digestOf(copy, asked.time()));
                }
            } catch (IOException | GitAPIException | RuntimeException unusable) {
                // An older bundle may still do. The time is asked again, because its end arrives here too.
                asked.time().check();
            }
        }
        return Optional.empty();
    }

    /** For a test: where the files of this proof are. */
    Path directory() {
        return directory;
    }

    /**
     * JGit checks the pack's own checksum, the commits it builds on, and that no object of the change is missing. The files
     * go at once: a build can have many bundles, and each one that does not rebuild would leave as much as it holds.
     */
    private boolean isRebuilt(Path copy, Ref offered, TimeLimit time) throws IOException, GitAPIException {
        Path fresh = Files.createTempDirectory(directory, "rebuilt-");
        try (Git git = withForgeObjects(fresh)) {
            RefUpdate base = git.getRepository().updateRef(BASE_REF);
            base.setNewObjectId(ObjectId.fromString(baseCommit));
            base.forceUpdate();
            git.fetch()
                    .setRemote(copy.toAbsolutePath().toString())
                    .setRefSpecs(new RefSpec("+" + offered.getName() + ":" + PROOF_REF))
                    .setTagOpt(TagOpt.NO_TAGS)
                    .setCheckFetchedObjects(true)
                    .setProgressMonitor(stoppedBy(time))
                    .call();
            Ref rebuilt = git.getRepository().getRefDatabase().exactRef(PROOF_REF);
            git.getRepository().getObjectDatabase().close();
            return rebuilt != null && offered.getObjectId().equals(rebuilt.getObjectId());
        } finally {
            ScratchFiles.delete(fresh);
        }
    }

    /** A new repository that has what the forge sent, and nothing else. */
    private Git withForgeObjects(Path fresh) throws IOException, GitAPIException {
        Git.init().setBare(true).setDirectory(fresh.toFile()).call().close();
        link(forgeObjects, fresh.resolve("objects"));
        return Git.open(fresh.toFile());
    }

    private static ProgressMonitor stoppedBy(TimeLimit time) {
        return new EmptyProgressMonitor() {
            @Override
            public boolean isCancelled() {
                try {
                    time.check();
                    return false;
                } catch (IOException over) {
                    return true;
                }
            }
        };
    }

    /** Hard links: git never changes an object file, and a copy of a whole repository would cost its size again. */
    private static void link(Path from, Path to) throws IOException {
        List<Path> files;
        try (Stream<Path> found = Files.walk(from)) {
            files = found.filter(Files::isRegularFile).toList();
        }
        for (Path file : files) {
            Path target = to.resolve(from.relativize(file).toString());
            Files.createDirectories(target.getParent());
            Files.createLink(target, file);
        }
    }

    /** Never throws: what is left goes with the container. */
    @Override
    public void close() {
        PublishRepo.releaseAllPackWindows();
        ScratchFiles.delete(directory);
    }
}
