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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransport;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link MooTransport} over the JDK's own WebSocket client ({@code java.net.http}). It is the same on every
 * openHAB version, unlike the Jetty openHAB ships, whose WebSocket API changed with openHAB 5.3.
 *
 * <p>
 * MOO messages travel as binary WebSocket messages, one message per frame. The JDK may hand a message over in
 * parts; they are joined here, up to a cap. A text message can only mean the peer is not a Roon core, and it
 * tears the connection down, as does a message over the cap.
 *
 * <p>
 * Frames are sent from several threads (request senders, the ping answer on the receive thread, the keepalive
 * on the scheduler), while the JDK allows only one unfinished send at a time. Sends are therefore serialized on
 * a lock, and each waits for its completion. A send that cannot finish in time means the connection is stuck,
 * and the connection is aborted.
 *
 * <p>
 * {@link #abort()} skips the close handshake deliberately: a Roon core poisoned by a bad frame stops answering
 * even that, so the polite path can linger. A hard disconnect is observed to be harmless: the core accepts the
 * next connection normally.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class WebSocketMooTransport implements MooTransport, WebSocket.Listener {

    /** Generous cap for a single MOO frame; sized for the image service's full-image bodies. */
    static final int MAX_FRAME_BYTES = 16 * 1024 * 1024;
    private static final long SEND_TIMEOUT_MILLIS = 10_000;
    /** How long a polite close waits for the peer's answer before the connection is dropped anyway. */
    private static final long CLOSE_GRACE_MILLIS = 5_000;
    private static final byte[] PING_PAYLOAD = { 'R' };

    private final Logger logger = LoggerFactory.getLogger(WebSocketMooTransport.class);

    private final MooTransportListener listener;
    private final int maxFrameBytes;
    private final long sendTimeoutMillis;
    private final long closeGraceMillis;
    private final Object sendLock = new Object();
    private final AtomicBoolean closedNotified = new AtomicBoolean();
    /** Set by {@link #close()}/{@link #abort()}: no connection is accepted (or kept) from then on. */
    private final AtomicBoolean terminated = new AtomicBoolean();
    /** The parts of the message being received; only touched by the JDK's listener calls, which come in turn. */
    private final ByteArrayOutputStream partialFrame = new ByteArrayOutputStream();

    private volatile @Nullable WebSocket webSocket;
    private volatile @Nullable String pendingCloseReason;

    /**
     * Creates the transport; pass it to {@code WebSocket.Builder.buildAsync} as the listener.
     *
     * @param listener receives frames and the close event
     */
    public WebSocketMooTransport(MooTransportListener listener) {
        this(listener, MAX_FRAME_BYTES, SEND_TIMEOUT_MILLIS, CLOSE_GRACE_MILLIS);
    }

    // package-private so tests can shrink the limits
    WebSocketMooTransport(MooTransportListener listener, int maxFrameBytes, long sendTimeoutMillis,
            long closeGraceMillis) {
        this.listener = listener;
        this.maxFrameBytes = maxFrameBytes;
        this.sendTimeoutMillis = sendTimeoutMillis;
        this.closeGraceMillis = closeGraceMillis;
    }

    /**
     * Takes over the connection the opening handshake produced. The JDK's {@link #onOpen} does the same, but it
     * can run after the connect call has returned, and the session sends its first request at once.
     *
     * @param webSocket the open connection
     */
    void opened(WebSocket webSocket) {
        this.webSocket = webSocket;
        // a connection can complete its handshake after the owner has already given up on this transport (e.g. a
        // connect timeout); left alone it would sit open with nobody to ever close it
        if (terminated.get()) {
            webSocket.abort();
        }
    }

    @Override
    public void send(byte[] frame) throws IOException {
        sendAndWait("send", ByteBuffer.wrap(frame), false);
    }

    @Override
    public void sendPing() throws IOException {
        sendAndWait("ping", ByteBuffer.wrap(PING_PAYLOAD), true);
    }

    private void sendAndWait(String what, ByteBuffer payload, boolean ping) throws IOException {
        WebSocket webSocket = this.webSocket;
        if (webSocket == null || terminated.get() || webSocket.isOutputClosed()) {
            throw new IOException("websocket is not open");
        }
        boolean timedOut = false;
        synchronized (sendLock) {
            try {
                CompletableFuture<?> sending = ping ? webSocket.sendPing(payload) : webSocket.sendBinary(payload, true);
                sending.get(sendTimeoutMillis, TimeUnit.MILLISECONDS);
            } catch (ExecutionException e) {
                Throwable cause = causeOf(e);
                throw new IOException("websocket " + what + " failed: " + describe(cause), cause);
            } catch (TimeoutException e) {
                timedOut = true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("websocket " + what + " was interrupted");
            } catch (RuntimeException e) {
                throw new IOException("websocket " + what + " failed: " + describe(e), e);
            }
        }
        if (timedOut) {
            // a send that cannot finish holds up every later one: the connection is stuck. Aborted outside the
            // lock, so the close notification never runs while holding it.
            pendingCloseReason = "websocket " + what + " timed out";
            abort();
            throw new IOException("websocket " + what + " timed out");
        }
    }

    @Override
    public void close() {
        terminated.set(true);
        WebSocket webSocket = this.webSocket;
        if (webSocket != null) {
            // the close frame goes out, but nothing waits for the peer's answer (an unhealthy core never sends
            // one); a healthy peer answers and the JDK ends the connection, otherwise it is dropped after a grace
            webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "done");
            CompletableFuture.delayedExecutor(closeGraceMillis, TimeUnit.MILLISECONDS).execute(webSocket::abort);
        }
        notifyClosed("closed locally");
    }

    @Override
    public void abort() {
        terminated.set(true);
        WebSocket webSocket = this.webSocket;
        if (webSocket != null) {
            webSocket.abort();
        }
        notifyClosed("aborted locally");
    }

    @Override
    @NonNullByDefault({})
    public void onOpen(WebSocket webSocket) {
        opened(webSocket);
        if (!terminated.get()) {
            webSocket.request(1);
        }
    }

    @Override
    @NonNullByDefault({})
    public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
        if (partialFrame.size() + data.remaining() > maxFrameBytes) {
            logger.debug("Closing connection: peer sent a message larger than {} bytes", maxFrameBytes);
            pendingCloseReason = "peer sent a message larger than " + maxFrameBytes + " bytes";
            abort();
            return null;
        }
        byte[] part = new byte[data.remaining()];
        data.get(part);
        partialFrame.writeBytes(part);
        if (last) {
            byte[] frame = partialFrame.toByteArray();
            partialFrame.reset();
            listener.onFrame(frame);
        }
        webSocket.request(1);
        return null;
    }

    @Override
    @NonNullByDefault({})
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        // MOO is carried in binary messages only; text means this is not a Roon core
        logger.debug("Closing connection: peer sent a text frame");
        pendingCloseReason = "peer sent a text frame";
        abort();
        return null;
    }

    @Override
    @NonNullByDefault({})
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        // the JDK answers the close handshake and ends the connection once this returns
        notifyClosed(reason == null || reason.isEmpty() ? "websocket closed (" + statusCode + ")" : reason);
        return null;
    }

    @Override
    @NonNullByDefault({})
    public void onError(WebSocket webSocket, Throwable error) {
        // the JDK has already torn the connection down, and no close event follows an error
        notifyClosed(error == null ? "websocket failed" : describe(error));
    }

    private void notifyClosed(String fallbackReason) {
        if (closedNotified.compareAndSet(false, true)) {
            String pending = pendingCloseReason;
            listener.onClosed(pending != null ? pending : fallbackReason);
        }
    }

    /** The failure an {@link ExecutionException} carries, or the exception itself if it carries none. */
    static Throwable causeOf(ExecutionException e) {
        Throwable cause = e.getCause();
        return cause != null ? cause : e;
    }

    /** A failure's message, or the name of its type where it has none. */
    static String describe(Throwable t) {
        String message = t.getMessage();
        return message == null || message.isEmpty() ? t.getClass().getSimpleName() : message;
    }
}
