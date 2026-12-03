package dev.codespire.orchestrator.ws;

import dev.codespire.orchestrator.factory.RunsBroadcaster;
import io.quarkus.websockets.next.OnOpen;
import io.quarkus.websockets.next.WebSocket;
import jakarta.annotation.security.RolesAllowed;

/**
 * Single-row pushes ({@link RunsBroadcaster}), and nothing on open. A run page reads its run over REST when the socket
 * opens and on a frame naming it; the runs list reads its page again on any frame, because a page cannot tell whether a
 * changed run belongs on it.
 */
@WebSocket(path = "/api/ws/runs", endpointId = RunsSocket.ENDPOINT_ID)
@RolesAllowed({"spire-viewer", "spire-admin"})
public class RunsSocket {

    public static final String ENDPOINT_ID = RunsBroadcaster.ENDPOINT_ID;

    /** Sends nothing: the client reads over REST when the socket opens. Quarkus needs one handler on an endpoint. */
    @OnOpen
    public void onOpen() {
    }
}
