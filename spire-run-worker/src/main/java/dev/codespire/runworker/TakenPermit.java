package dev.codespire.runworker;

/**
 * A permit that this worker has in hand ({@link PermitHandBack#taken}). Either {@link #run} or {@link #drop} must be called,
 * once: until then a drain and a stop wait for it.
 *
 * @param work    what this worker does with it, for any thread
 * @param release lets it go when the work could not begin
 */
record TakenPermit(Runnable work, Runnable release) implements Runnable {

    @Override
    public void run() {
        work.run();
    }

    void drop() {
        release.run();
    }
}
