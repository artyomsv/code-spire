package dev.codespire.workspace;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Ref;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/** An agent-written bundle, copied to where the agent cannot reach it, and what the copy says about itself. */
final class BundleCopy {

    private static final int BUFFER_BYTES = 8192;

    private BundleCopy() {
    }

    /**
     * @param maxBytes a longer bundle is refused while it is read
     * @param time     asked before each block
     */
    record Limits(long maxBytes, TimeLimit time) {
        static Limits of(long maxBytes) {
            return new Limits(maxBytes, TimeLimit.NONE);
        }
    }

    /**
     * A private copy in {@code store}, refused the moment it exceeds the cap.
     *
     * <p>The path must be a REGULAR FILE, checked without following symlinks. The agent names this
     * inode, and JGit picks its transport by inspecting the target: a directory that happens to be a
     * git repository selects the local transport, which reads agent-authored config and follows
     * {@code objects/info/alternates}, instead of the bundle transport. A symlink points the read at
     * any path the publisher can reach.
     *
     * <p><b>The check and the open are not one operation, so the open must not follow links on its
     * own account.</b> This path lives on {@code /handoff}, which the agent writes, and the two
     * calls are two syscalls: a rename-over in between made {@code Files.newInputStream} — which
     * FOLLOWS symlinks — copy an arbitrary file the publisher can read, and its own
     * {@code /proc/self/environ} carries the git secret. {@link #openWithoutFollowing} closes that
     * by refusing a link at the open itself, so winning the race gains nothing.
     *
     * <p>What remains, stated rather than implied: a FIFO substituted after the attribute check
     * still opens, and a read from one with no writer blocks. That is a hang bounded by the run's
     * wall clock, not a disclosure, and NIO cannot express a non-blocking open.
     */
    static Path into(Path store, Path bundle, Limits limits) throws IOException {
        BasicFileAttributes attributes =
                Files.readAttributes(bundle, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            throw new IOException("handoff bundle is not a regular file: " + bundle.getFileName());
        }

        Path copy = store.resolve("incoming.bundle");
        long copied = 0;
        byte[] buffer = new byte[BUFFER_BYTES];
        try (InputStream in = Channels.newInputStream(openWithoutFollowing(bundle));
             OutputStream out = Files.newOutputStream(copy,
                     StandardOpenOption.CREATE,
                     StandardOpenOption.TRUNCATE_EXISTING,
                     StandardOpenOption.WRITE)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                limits.time().check();
                copied += read;
                if (copied > limits.maxBytes()) {
                    // Refused DURING the read: an object bomb is never fully materialised, and the
                    // cap bounds bytes actually consumed rather than a size the agent could restate.
                    throw new BundleTooLargeException(copied, limits.maxBytes());
                }
                out.write(buffer, 0, read);
            }
        }
        return copy;
    }

    /**
     * Opens a file for reading and refuses a symlink in the SAME operation.
     *
     * <p>{@code Set.of}, not {@code EnumSet.of}: {@link StandardOpenOption} and
     * {@link LinkOption} are two different enums, so the enum-set form does not compile. Both
     * implement {@code OpenOption}, which is what this set is.
     *
     * <p>Package-private so a test can drive the open ALONE. Routing a test through
     * {@link PublishRepo#fetchBundle} would be satisfied by the attribute check that runs before it,
     * and so would pass with this open still following links.
     *
     * @throws IOException if the path is a symlink, a directory, or unreadable
     */
    static SeekableByteChannel openWithoutFollowing(Path file) throws IOException {
        return Files.newByteChannel(file, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
    }

    /** The SHA-256 of a copy, in hex. It names the bytes, which the ref in the bundle's header does not. */
    static String digestOf(Path copy, TimeLimit time) throws IOException {
        MessageDigest digest = sha256();
        byte[] buffer = new byte[BUFFER_BYTES];
        try (InputStream in = Files.newInputStream(copy)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                time.check();
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java has SHA-256", impossible);
        }
    }

    /**
     * The one ref the bundle offers, refused before a single object is fetched. It is a claim of the bundle's
     * header: nothing here says that the objects are there ({@link BundleProof}).
     *
     * <p>A refspec cannot do this job. What a bundle advertises depends on how it was created:
     * {@code git bundle create f base..HEAD} names its ref {@code HEAD}, not
     * {@code refs/heads/<branch>}, so a {@code +refs/heads/*} refspec matches nothing — and
     * {@code fetch()} then returns NORMALLY with zero tracking updates, leaving an empty ref
     * database and no error to notice.
     */
    static Ref soleRef(Path bundle) throws GitAPIException, IOException {
        List<Ref> offered = new ArrayList<>(Git.lsRemoteRepository()
                .setRemote(bundle.toAbsolutePath().toString())
                .setHeads(false)
                .setTags(false)
                .call());
        offered.sort(Comparator.comparing(Ref::getName));

        if (offered.isEmpty()) {
            throw new EmptyBundleException(bundle.getFileName().toString());
        }
        if (offered.size() > 1) {
            // "Take the first ref" is not a decision — it is an ordering accident of the ref
            // database, and the branch that won would be the one nobody chose.
            throw new AmbiguousBundleException(offered.stream().map(Ref::getName).toList());
        }
        return offered.getFirst();
    }
}
