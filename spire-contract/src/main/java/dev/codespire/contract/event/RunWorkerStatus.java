package dev.codespire.contract.event;

import java.time.Instant;
import java.util.List;

/**
 * What one run worker says of itself on {@code cs.run-worker-status}, keyed by {@code workerId}: once after its startup
 * checks passed, then every 30 seconds and at each change of what it lists, and once with no slot when it stops. The
 * orchestrator keeps the last one of each worker and sends factory work only to a worker with a free slot.
 *
 * <p>The lists are null in the status of an older worker, which is not the same as an empty one: null says nothing, and
 * empty says "none".
 *
 * @param workerId   the worker process; a restarted worker is another one
 * @param arm        the name of the runtime that places the worker's run units, for a person: nothing decides by it
 * @param buildSlots how many factory runs it takes at once: 0 when its build lane is off, and when it stops.
 *                   Boxed, so that a status without it is not read as 0
 * @param sequence   counts this worker's statuses from 1, so a lower number is not a status: a receiver takes a status only when it is newer than its last one
 * @param at         the worker's own clock, for a person who reads the topic. The receiver does not compare it: its
 *                   own database says when it saw a worker
 * @param partitions the partitions of {@code cs.run-commands} that it reads now; none in a drain and in a stop
 * @param holds      what holds its build slots now: a run id, or the attempt id of a check. True in a drain and in a
 *                   stop too
 * @param stopped    true only in the last status of a worker that stops. A draining one says 0 slots as well, and
 *                   finishes what it holds
 * @param host       the host on which it makes its run units ({@link dev.codespire.contract.store.HostPlace}). Null from an
 *                   older worker, which then counts as one that can read every build
 * @param toolImages how it makes the image of a check that has tools. Null from an older worker, which cannot make one and
 *                   would run the check in the agent image: it must never get such a check
 */
public record RunWorkerStatus(String workerId, String arm, Integer buildSlots, long sequence, Instant at,
                              List<Integer> partitions, List<String> holds, Boolean stopped, String host, ToolImages toolImages) {

    public RunWorkerStatus {
        partitions = partitions == null ? null : List.copyOf(partitions);
        holds = holds == null ? null : List.copyOf(holds);
    }

    /** What a worker of an older version says. */
    public RunWorkerStatus(String workerId, String arm, Integer buildSlots, long sequence, Instant at) {
        this(workerId, arm, buildSlots, sequence, at, null, null, null);
    }

    /** What a worker says that does not name its host yet. */
    public RunWorkerStatus(String workerId, String arm, Integer buildSlots, long sequence, Instant at,
                           List<Integer> partitions, List<String> holds, Boolean stopped) {
        this(workerId, arm, buildSlots, sequence, at, partitions, holds, stopped, null);
    }

    /** What a worker says that makes no images for checks. */
    public RunWorkerStatus(String workerId, String arm, Integer buildSlots, long sequence, Instant at,
                           List<Integer> partitions, List<String> holds, Boolean stopped, String host) {
        this(workerId, arm, buildSlots, sequence, at, partitions, holds, stopped, host, null);
    }
}
