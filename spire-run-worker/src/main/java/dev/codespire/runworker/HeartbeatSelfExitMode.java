package dev.codespire.runworker;

/**
 * What a run worker does itself when it has not written its lease heartbeat for longer than the limit
 * ({@code spire.run.heartbeat-self-exit}, {@link HeartbeatSelfExit}).
 */
public enum HeartbeatSelfExitMode {

    /** Stop through the normal shutdown with a non-zero code, so Compose's restart policy starts it again (default). */
    EXIT,

    /** Stay up and leave it to the liveness probe: the chart sets this, because a self-exit would race the kubelet. */
    OFF
}
