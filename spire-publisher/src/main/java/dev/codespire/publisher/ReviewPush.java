package dev.codespire.publisher;

import dev.codespire.workspace.ChangeSet;
import dev.codespire.workspace.PushRefusedException;
import dev.codespire.workspace.PushRefusedException.Category;
import java.util.Optional;
import org.eclipse.jgit.api.errors.GitAPIException;

/** One gated head under one permit. Only the decisive answer goes to the worker. */
record ReviewPush(PublicationPolicy permit, String branch, Remote remote, Pause pause, OutcomeWriter outcome) {
    interface Remote {
        Optional<String> read(String branch) throws GitAPIException;
        void write(String head, String branch, String expected) throws GitAPIException;
    }

    interface Pause {
        void sleep(long millis) throws InterruptedException;
    }

    boolean deliver(ChangeSet changes) {
        int writes = 0;
        Category refusal = null;
        boolean writable = true;
        while (true) {
            Optional<String> head;
            try {
                head = remote.read(branch);
            } catch (GitAPIException unreadable) {
                unreadable(refusal);
                return false;
            }
            if (head.filter(permit.head()::equals).isPresent()) return pushed(changes);
            if (head.filter(permit.expectedRemoteHead()::equals).isEmpty()) return moved();
            if (!writable || !authorized()) return unchanged(writes, refusal);
            writes++;
            try {
                remote.write(permit.head(), branch, permit.expectedRemoteHead());
                return pushed(changes);
            } catch (PushRefusedException rejected) {
                refusal = rejected.category();
                writable = retry(refusal, writes);
            } catch (GitAPIException transport) {
                refusal = null;
                writable = false;
            }
            // Even after expiry, interruption or the final write, reconcile once without another push.
        }
    }

    private boolean moved() {
        outcome.failed("REMOTE_HEAD_MOVED", "The destination changed or disappeared");
        return false;
    }

    private boolean retry(Category refusal, int writes) {
        return refusal == Category.INTERNAL && writes < 3 && waitForRetry(writes);
    }

    private void unreadable(Category refusal) {
        if (refusal == null) outcome.failed("TRANSPORT_UNRESOLVED", "The destination could not be read");
        else if (refusal == Category.MOVED) outcome.failed("MOVEMENT_UNRESOLVED", "The destination could not be read");
        else outcome.failed("REFUSAL_UNRESOLVED", refusal.name());
    }

    private boolean authorized() {
        return !Thread.currentThread().isInterrupted() && permit.validNow();
    }

    private boolean waitForRetry(int seconds) {
        if (!authorized() || !permit.clock().instant().plusSeconds(seconds).isBefore(permit.expiresAt())) return false;
        try {
            pause.sleep(seconds * 1000L);
            return authorized();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean unchanged(int writes, Category refusal) {
        if (writes == 0) {
            outcome.failed("PUBLICATION_PERMIT_EXPIRED", "The publication permit is not currently valid");
        } else if (refusal == null) {
            outcome.failed("PUSH_TRANSPORT_FAILED", "The forge connection failed");
        } else if (refusal != Category.MOVED) {
            outcome.refusalOnOriginalHead(refusal.name());
        } else {
            outcome.failed("NON_FAST_FORWARD", refusal.name());
        }
        return false;
    }

    private boolean pushed(ChangeSet changes) {
        outcome.pushed("refs/heads/" + branch, changes.paths());
        return true;
    }
}
