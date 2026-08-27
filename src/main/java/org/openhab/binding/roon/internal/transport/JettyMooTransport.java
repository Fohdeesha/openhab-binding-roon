/**
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.roon.internal.transport;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.StatusCode;
import org.eclipse.jetty.websocket.api.WebSocketListener;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransport;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link MooTransport} over a Jetty WebSocket session.
 *
 * <p>
 * MOO messages travel as binary WebSocket messages, one message per frame; a text frame can only mean the peer
 * is not a Roon core, and tears the connection down. Sends are serialized on a lock because Jetty's blocking
 * send must not be entered concurrently, and frames are sent from several threads (request senders, the ping
 * answer on the receive thread, the keepalive on the scheduler).
 *
 * <p>
 * {@link #abort()} skips the close handshake deliberately: a Roon core poisoned by a bad frame stops answering
 * even that, so the polite path can linger until some other timeout. A hard disconnect is observed to be
 * harmless — the core accepts the next connection normally.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class JettyMooTransport implements MooTransport, WebSocketListener {

    private final Logger logger = LoggerFactory.getLogger(JettyMooTransport.class);

    private final MooTransportListener listener;
    private final Object sendLock = new Object();
    private final AtomicBoolean closedNotified = new AtomicBoolean();

    private volatile @Nullable Session session;
    private volatile @Nullable String pendingCloseReason;

    /**
     * Creates the transport; pass it to Jetty's {@code WebSocketClient.connect} as the WebSocket endpoint.
     *
     * @param listener receives frames and the close event
     */
    public JettyMooTransport(MooTransportListener listener) {
        this.listener = listener;
    }

    @Override
    public void send(byte[] frame) throws IOException {
        Session session = this.session;
        if (session == null || !session.isOpen()) {
            throw new IOException("websocket is not open");
        }
        synchronized (sendLock) {
            session.getRemote().sendBytes(ByteBuffer.wrap(frame));
        }
    }

    @Override
    public void sendPing() throws IOException {
        Session session = this.session;
        if (session == null || !session.isOpen()) {
            throw new IOException("websocket is not open");
        }
        synchronized (sendLock) {
            session.getRemote().sendPing(ByteBuffer.wrap(new byte[] { 'R' }));
        }
    }

    @Override
    public void close() {
        Session session = this.session;
        if (session != null) {
            try {
                session.close(StatusCode.NORMAL, "done");
            } catch (RuntimeException e) {
                logger.debug("WebSocket close failed: {}", e.getMessage());
            }
        }
        // do not wait for the peer's close reply — an unhealthy core never sends one
        notifyClosed("closed locally");
    }

    @Override
    public void abort() {
        Session session = this.session;
        if (session != null) {
            try {
                session.disconnect();
            } catch (IOException | RuntimeException e) {
                logger.debug("WebSocket disconnect failed: {}", e.getMessage());
            }
        }
        notifyClosed("aborted locally");
    }

    @Override
    public void onWebSocketConnect(@Nullable Session session) {
        this.session = session;
    }

    @Override
    public void onWebSocketBinary(byte @Nullable [] payload, int offset, int length) {
        if (payload == null) {
            return;
        }
        listener.onFrame(Arrays.copyOfRange(payload, offset, offset + length));
    }

    @Override
    public void onWebSocketText(@Nullable String message) {
        // MOO is carried in binary frames only; text means this is not a Roon core
        logger.debug("Closing connection: peer sent a text frame");
        pendingCloseReason = "peer sent a text frame";
        abort();
    }

    @Override
    public void onWebSocketError(@Nullable Throwable cause) {
        // Jetty follows an error with the close event; keep the cause as the reason to report there
        if (cause != null) {
            pendingCloseReason = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        }
    }

    @Override
    public void onWebSocketClose(int statusCode, @Nullable String reason) {
        notifyClosed(reason == null || reason.isEmpty() ? "websocket closed (" + statusCode + ")" : reason);
    }

    private void notifyClosed(String fallbackReason) {
        if (closedNotified.compareAndSet(false, true)) {
            String pending = pendingCloseReason;
            listener.onClosed(pending != null ? pending : fallbackReason);
        }
    }
}
