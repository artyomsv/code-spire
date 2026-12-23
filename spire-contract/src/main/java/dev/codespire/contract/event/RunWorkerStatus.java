package dev.codespire.contract.event;

import java.time.Instant;

/**
 * What one run worker says of itself on {@code cs.run-worker-status}, keyed by {@code workerId}: once after its startup
 * checks passed, then every 30 seconds, and once with no slot when it stops. The orchestrator keeps the last one of
 * each worker and sends factory work only while the workers it saw lately have a free slot.
 *
 * @param workerId   the worker process; a restarted worker is another one
 * @param arm        the name of the runtime that places the worker's run units, for a person: nothing decides by it
 * @param buildSlots how many factory runs it takes at once: 0 when its build lane is off, and when it stops.
 *                   Boxed, so that a status without it is not read as 0
 * @param sequence   counts this worker's statuses from 1, so a lower number is not a status: a receiver takes a status only when it is newer than its last one
 * @param at         the worker's own clock, for a person who reads the topic. The receiver does not compare it: its
 *                   own database says when it saw a worker
 */
public record RunWorkerStatus(String workerId, String arm, Integer buildSlots, long sequence, Instant at) {
}
