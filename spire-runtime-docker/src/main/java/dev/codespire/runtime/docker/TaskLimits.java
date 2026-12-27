package dev.codespire.runtime.docker;

/**
 * How many processes and threads one container of a run may have. A fork bomb in an unconfined container exhausts the
 * HOST's pid_max, not just its own. The kernel counts a thread as a process.
 *
 * <p>The model and egress proxies and the sign-in container have smaller limits of their own.
 */
final class TaskLimits {

    /**
     * The containers that run this project's own code (clone, prepare and publisher), and the agent and the check commands
     * when the deployment names no other number for them.
     */
    static final long STANDARD = 512;

    private TaskLimits() {
    }
}
