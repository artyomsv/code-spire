package dev.codespire.orchestrator.ws;

import io.quarkus.websockets.next.OnOpen;
import io.quarkus.websockets.next.WebSocket;
import jakarta.annotation.security.RolesAllowed;

/**
 * Live feed for the reviews list (spire-ui): {@code {"changed":[ids]}} whenever reviews change, sent by
 * {@link ReviewChangeNotices}, and nothing on open. The list reads its page over REST on open and on each notice, so a
 * notice missed while the socket was down costs nothing. Read-side transport only.
 */
@WebSocket(path = "/api/ws/reviews", endpointId = ReviewChangeNotices.ENDPOINT_ID)
@RolesAllowed({"spire-viewer", "spire-admin"})
public class ReviewsSocket {

    /** Sends nothing: the client reads over REST when the socket opens. Quarkus needs one handler on an endpoint. */
    @OnOpen
    public void onOpen() {
    }
}
