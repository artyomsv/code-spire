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

    /** @param runs the forge's ids of the runs to start again; empty unless {@code state} is {@code POSSIBLE} */
    record Possible(State state, List<String> runs) {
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
        /** No answer, or one that can change. A run may have started. */
        FAILED
    }

    /** Only reads. A read that fails throws, because it says nothing about the checks. */
    default Possible possible(RepoRef repo, String head, List<FailedCheck> failed) {
        return Possible.not(State.IMPOSSIBLE);
    }

    /** Runs the failed jobs of {@code runs} again. */
    default Answer start(RepoRef repo, List<String> runs) {
        return Answer.REFUSED;
    }
}
