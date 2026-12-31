package dev.codespire.contract.port;

import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.RepoRef;

import java.util.List;

/** Runs the failed checks of a head again on the forge's own CI (artyomsv/code-spire#788). */
public interface CheckReruns {
    /** A forge whose checks cannot run again here. */
    CheckReruns NONE = new CheckReruns() {
    };

    /** Whether the failed checks of a head can run again. */
    enum State {
        /** Each of them belongs to a run that has ended and that the forge can start again. */
        POSSIBLE,
        /** One of their runs has other work in progress; the forge starts it again only after that. */
        NOT_YET,
        /** One of them cannot run again, or its run was cancelled, or not every failed check is known. */
        IMPOSSIBLE,
        /** The account may not do this, and that stays so until a person changes its access. */
        REFUSED
    }

    /** A run of the forge's CI in the attempt that was looked at. */
    record Run(String id, int attempt) {
    }

    /** @param runs the runs to start again; empty unless {@code state} is {@code POSSIBLE} */
    record Possible(State state, List<Run> runs) {
        public Possible {
            runs = List.copyOf(runs);
        }

        public static Possible not(State state) {
            return new Possible(state, List.of());
        }
    }

    enum Answer {
        /** At least one run started and none was refused. */
        STARTED,
        /** Every run was refused, and a second request gets the same answer. */
        REFUSED,
        /** Some runs were refused; another one started, or may have. */
        PARTLY_REFUSED,
        /** No answer, one that can change, or a run that is no longer the one looked at. A run may have started. */
        FAILED
    }

    /** Only reads. A read that fails throws, because it says nothing about the checks. */
    default Possible possible(RepoRef repo, String head, List<FailedCheck> failed) {
        return Possible.not(State.IMPOSSIBLE);
    }

    enum Settlement { SETTLED, PENDING, REFUSED }

    record Observation(String head, List<String> runIds, List<FailedCheck> failed) {
        public Observation {
            runIds = List.copyOf(runIds);
            failed = List.copyOf(failed);
        }
    }

    /** Read only. Check claimed workflows and current failed jobs even when no more requests are allowed. */
    default Settlement settlement(RepoRef repo, Observation observation) {
        return Settlement.SETTLED;
    }

    /** Runs the failed jobs of {@code runs} again. A run that has changed since is left alone: a person may have cancelled it. */
    default Answer start(RepoRef repo, List<Run> runs) {
        return Answer.REFUSED;
    }
}
