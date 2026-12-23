package dev.codespire.publisher;

import dev.codespire.workspace.BaseMerge;
import dev.codespire.workspace.CheckpointBundles;
import dev.codespire.workspace.CheckpointMissingException;
import dev.codespire.workspace.GitCredential;
import dev.codespire.workspace.WorkspaceClone;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.JGitInternalException;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Map;

/**
 * The init container's entrypoint ({@code spire-clone}): populates {@code /workspace} at the base
 * commit on the run's branch, then exits.
 *
 * <p><b>It is meant to hold a READ-only credential and today holds the machine account's one
 * secret</b>, which can also write — {@code Credentials.scm} packs the same value into both slots.
 * The isolation that does hold is the one that matters most: the AGENT gets no git credential,
 * JGit persists none under the workspace, and the remote is removed once the clone is done, so
 * nothing the model can influence ever sees it. The second line of defence — a token that could
 * not push even if it leaked — is not there yet. See {@code docs/UNVERIFIED.md} §E.
 *
 * <p>The commit identity written into the workspace is the clone credential's username; the
 * e-mail is a placeholder under {@value #IDENTITY_DOMAIN} because the machine account's real
 * address is not part of the run command at M0. The forge attributes the push to the account that
 * authenticated it either way.
 */
public final class CloneMain {

    /** The RFC 2606 reserved TLD: unmistakably not a real mailbox. */
    static final String IDENTITY_DOMAIN = "factory.invalid";

    private static final String DEFAULT_WORKSPACE_DIR = "/workspace";

    private CloneMain() {
    }

    public static void main(String[] args) {
        int exit = run(System.getenv(), System.out);
        if (exit != 0) System.exit(exit);
    }

    /** @return 0 populated, 1 clone failed, {@value VerifyPrepareMain#CHECKPOINT_MISSING} checkpoint missing */
    static int run(Map<String, String> env, PrintStream stdout) {
        OutcomeWriter outcome = new OutcomeWriter(stdout).hiding(StoreSettings.secretsIn(env));
        try {
            // BEFORE the clone, and before anything reads a credential. This is a JVM running
            // JGit, so it honours none of the CA or proxy variables the runtime injects until
            // something turns them into a trust store and a ProxySelector. Without it the clone
            // fails at the forge on every TLS-inspecting network -- the failure FR-F14 exists to
            // remove, and the one the mount test cannot see.
            CorporateTransport.apply(env);
            String remote = RemoteUri.validated(Env.required(env, "SPIRE_REMOTE_URI"));
            String branch = Env.required(env, "SPIRE_BRANCH");
            String base = Env.required(env, "SPIRE_BASE_COMMIT");
            String username = Env.required(env, "SPIRE_CLONE_USERNAME");
            String secret = Env.required(env, "SPIRE_CLONE_SECRET");
            Path workspace = Path.of(env.getOrDefault("SPIRE_WORKSPACE_DIR", DEFAULT_WORKSPACE_DIR));
            outcome = new OutcomeWriter(stdout, username, secret).hiding(StoreSettings.secretsIn(env));
            Checkpoint checkpoint = checkpointOf(env);
            if (checkpoint != null) {
                StoredHandoff.fetch(env, new StoredHandoff.Wanted(checkpoint.head(), checkpoint.bundles()));
            }

            // A land fix (M4 slice 7a) names its pull request's base, kept under refs/spire-base for a merge; a
            // fork's head is on no branch (harness reviews step 8), so init fetches the pull request's own ref.
            // A review run names a clone depth (WorkspaceClone's shallow path); a build names none and clones all.
            populate(new WorkspaceClone.CloneRequest(remote, base, branch, workspace,
                    new GitCredential(username, secret), username, username + "@" + IDENTITY_DOMAIN,
                    optional(env, "SPIRE_FETCH_BRANCH"), optional(env, "SPIRE_FETCH_REF"))
                    .withShallowDepth(depthOf(env)), checkpoint, mergedBaseTipOf(env));
            return 0;
        } catch (CheckpointMissingException missing) {
            outcome.failed("CHECKPOINT_MISSING", missing.getMessage());
            return VerifyPrepareMain.CHECKPOINT_MISSING;
        } catch (StoreUnavailableException unavailable) {
            outcome.failed(StoredHandoff.UNAVAILABLE, unavailable.getMessage());
            return 1;
        } catch (IllegalStateException | IllegalArgumentException | IOException | GitAPIException
                 | JGitInternalException e) {
            // Configuration refusals, an unreachable base commit, the filesystem, and the transport:
            // each named, so a new failure mode surfaces as a crash to be classified.
            //
            // JGitInternalException is the classification of one that did. It extends
            // RuntimeException, NOT GitAPIException, so a dirty workspace directory escaped this
            // list entirely: the report was a stack trace on stderr, no JSON line was written, and
            // the run recorded "exit 1" with nothing to say. That is the failure this writer exists
            // to prevent, reached by the one JGit exception that is not part of its API surface.
            outcome.failed("CLONE_FAILED", e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        }
    }

    /**
     * Where a retried build starts (M4): another held run's checkpoint, read from that run's handoff
     * volume mounted read-only or from the build store, or null to start from the base.
     */
    record Checkpoint(String head, Path bundles, long maxBytes) {}

    /** {@code SPIRE_CLONE_DEPTH}: 0 when unset (the whole history); refused when it is not a positive number. */
    static int depthOf(Map<String, String> env) {
        String depth = optional(env, "SPIRE_CLONE_DEPTH");
        if (depth == null) return 0;
        int parsed;
        try {
            parsed = Integer.parseInt(depth.strip());
        } catch (NumberFormatException notANumber) {
            throw new IllegalArgumentException("SPIRE_CLONE_DEPTH is not a number: " + depth);
        }
        if (parsed < 1) throw new IllegalArgumentException("SPIRE_CLONE_DEPTH must be at least 1, got " + parsed);
        return parsed;
    }

    /** An environment variable, or null when it is unset or blank. */
    private static String optional(Map<String, String> env, String name) {
        String value = env.get(name);
        return value == null || value.isBlank() ? null : value;
    }

    /** The base commit init merges before the agent starts (artyomsv/code-spire#694), or null when there is none. */
    private static String mergedBaseTipOf(Map<String, String> env) {
        String tip = optional(env, "SPIRE_MERGED_BASE_TIP");
        if (tip != null && !tip.matches("[0-9a-f]{40}")) {
            throw new IllegalArgumentException("SPIRE_MERGED_BASE_TIP must be a full sha");
        }
        return tip;
    }

    private static Checkpoint checkpointOf(Map<String, String> env) {
        String head = env.get("SPIRE_CHECKPOINT_HEAD");
        if (head == null || head.isBlank()) return null;
        return new Checkpoint(head, Path.of(Env.required(env, "SPIRE_CHECKPOINT_DIR")),
                HandoffDirectory.maxBundleBytes(env));
    }

    /** Separate from {@link #run} so a test can use a local origin, which the remote rules refuse. */
    static void populate(String remote, String base, String branch, Path workspace, GitCredential credential,
                         String username, Checkpoint checkpoint) throws IOException, GitAPIException {
        populate(remote, base, branch, workspace, credential, username, checkpoint, null);
    }

    static void populate(String remote, String base, String branch, Path workspace, GitCredential credential,
                         String username, Checkpoint checkpoint, String fetchBranch) throws IOException, GitAPIException {
        populate(new WorkspaceClone.CloneRequest(remote, base, branch, workspace, credential, username,
                username + "@" + IDENTITY_DOMAIN, fetchBranch, null), checkpoint);
    }

    static void populate(WorkspaceClone.CloneRequest request, Checkpoint checkpoint)
            throws IOException, GitAPIException {
        populate(request, checkpoint, null);
    }

    /** @param mergedBaseTip the commit to merge once the branch stands where the run starts; null merges nothing */
    static void populate(WorkspaceClone.CloneRequest request, Checkpoint checkpoint, String mergedBaseTip)
            throws IOException, GitAPIException {
        WorkspaceClone.populate(request);
        if (checkpoint != null) CheckpointBundles.importInto(request.workspace(), checkpoint.bundles(), checkpoint.head(), checkpoint.maxBytes());
        if (mergedBaseTip != null) BaseMerge.into(request.workspace(), mergedBaseTip);
    }
}
