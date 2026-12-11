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
package org.openhab.binding.roon.internal.protocol.rpc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.moo.MooCodec;
import org.openhab.binding.roon.internal.protocol.moo.MooDecodeException;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;
import org.openhab.binding.roon.internal.protocol.moo.MooVerb;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonObject;

/**
 * The MOO RPC layer on top of one {@link MooTransport}: matches responses to the requests we sent, and routes
 * the requests the core sends to the service handlers we provide.
 *
 * <p>
 * Both peers number their requests independently (each starts at 0 — the two id spaces never mix, because an
 * id is only ever interpreted together with the message's verb). An exchange we open stays registered until its
 * {@code COMPLETE} arrives; exchanges like {@code register} never complete and keep delivering {@code CONTINUE}
 * responses for the connection's whole life. The callback is registered <em>before</em> the request bytes go
 * out, so a response cannot beat its handler.
 *
 * <p>
 * Mirroring the first-party client, protocol confusion is fatal for the connection rather than ignored: an
 * undecodable frame, a response for an unknown (or already completed) request id, a response callback that
 * throws, or an answer to the core that cannot be sent all abort the transport. A Roon core that has received a
 * bad frame goes silent while keeping the socket open, so limping on after confusion only produces an unusable
 * half-dead session; the recovery for everything is a fresh connection. A request of ours that cannot be sent is
 * the caller's to handle — a transport that no longer sends is on its way down and reports that itself.
 *
 * <p>
 * All callbacks — response callbacks, incoming request handlers and the closed listener — run on the
 * transport's receive thread and must not block.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class MooRpcConnection implements MooTransportListener {

    /** Header on incoming traffic that asks us not to log it routinely; the core sets it on its pings. */
    private static final String HEADER_LOGGING = "Logging";
    private static final String LOGGING_QUIET = "quiet";

    private final Logger logger = LoggerFactory.getLogger(MooRpcConnection.class);

    private final LongSupplier nanoClock;
    private final ConnectionClosedListener closedListener;
    private final Map<String, MooIncomingRequestHandler> services = new ConcurrentHashMap<>();

    private final Object stateLock = new Object();
    // guarded by stateLock (membership; values are only invoked outside the lock)
    private final Map<Integer, MooRpcCallback> pendingExchanges = new HashMap<>();
    private int nextRequestId;
    private boolean closed;

    private volatile @Nullable MooTransport transport;
    private volatile @Nullable String failReason;
    private volatile long lastReceivedNanos;

    /**
     * Told once when the connection is down, after every pending exchange received its
     * {@link MooRpcCallback#onConnectionLost()}.
     *
     * @author Fohdeesha - Initial contribution
     */
    public interface ConnectionClosedListener {

        /**
         * Called exactly once when the connection is down.
         *
         * @param reason a short human-readable cause, or {@code null} if none is known
         */
        void onConnectionClosed(@Nullable String reason);
    }

    /**
     * Creates the connection logic. Attach the transport with {@link #attach} once it is connected with this
     * instance as its listener.
     *
     * @param nanoClock the clock used for the liveness timestamp, normally {@code System::nanoTime}
     * @param closedListener told once when the connection is down
     */
    public MooRpcConnection(LongSupplier nanoClock, ConnectionClosedListener closedListener) {
        this.nanoClock = nanoClock;
        this.closedListener = closedListener;
        this.lastReceivedNanos = nanoClock.getAsLong();
    }

    /**
     * Attaches the connected transport. Must be called exactly once, immediately after connecting.
     *
     * @param transport the transport whose listener this connection is
     */
    public void attach(MooTransport transport) {
        this.transport = transport;
    }

    /**
     * Registers the handler for a service this extension provides to the core. All services are expected to be
     * registered before traffic starts; a request for a service without a handler is answered with
     * {@code InvalidRequest}.
     *
     * @param serviceName the full service name, e.g. {@code com.roonlabs.ping:1}
     * @param handler the handler answering the core's requests to that service
     * @throws IllegalStateException if the service already has a handler
     */
    public void registerService(String serviceName, MooIncomingRequestHandler handler) {
        if (services.putIfAbsent(serviceName, handler) != null) {
            throw new IllegalStateException("service already registered: " + serviceName);
        }
    }

    /**
     * Opens a new exchange: sends a {@code REQUEST} and registers the callback for its responses. The callback
     * is in place before the request bytes go out, so even an immediate response finds it.
     *
     * @param service the target service, e.g. {@code com.roonlabs.registry:1}
     * @param name the endpoint name within the service, e.g. {@code register}
     * @param body the JSON body, or {@code null} for a bodyless request
     * @param callback receives every response of the exchange
     * @return the request id used
     * @throws IOException if the connection is closed or the transport cannot send; the callback is unregistered
     *             again and will not be invoked — except when the connection closes concurrently with the call,
     *             where the closing thread may already have delivered {@link MooRpcCallback#onConnectionLost()}
     *             before the send failure surfaces here. Callbacks must tolerate that one overlap.
     */
    public int sendRequest(String service, String name, @Nullable JsonObject body, MooRpcCallback callback)
            throws IOException {
        int requestId;
        synchronized (stateLock) {
            if (closed) {
                throw new IOException("connection is closed");
            }
            requestId = nextRequestId++;
            pendingExchanges.put(requestId, callback);
        }
        MooMessage.Builder request = MooMessage.request(service, name).requestId(requestId);
        if (body != null) {
            request.jsonBody(body.toString());
        }
        try {
            requireTransport().send(MooCodec.encode(request.build()));
        } catch (IOException e) {
            synchronized (stateLock) {
                pendingExchanges.remove(requestId);
            }
            throw e;
        }
        return requestId;
    }

    /** Answers a request the core made with its terminal {@code COMPLETE}; used by {@link MooIncomingRequest}. */
    void sendComplete(int requestId, String name, @Nullable JsonObject body) throws IOException {
        synchronized (stateLock) {
            if (closed) {
                throw new IOException("connection is closed");
            }
        }
        MooMessage.Builder response = MooMessage.complete(name).requestId(requestId);
        if (body != null) {
            response.jsonBody(body.toString());
        }
        requireTransport().send(MooCodec.encode(response.build()));
    }

    /**
     * Returns the {@link System#nanoTime()}-style timestamp of the most recently received frame (or of the
     * connection's creation while nothing has arrived yet). This is the connection's liveness signal: once
     * registration traffic has started, a healthy core pings every 2 seconds, so a long silence means the
     * connection — or the core's interest in it — is gone.
     */
    public long getLastReceivedNanos() {
        return lastReceivedNanos;
    }

    /**
     * Closes the connection politely. Pending exchanges get {@link MooRpcCallback#onConnectionLost()} and the
     * closed listener fires; both happen immediately rather than waiting for the peer's close handshake, which
     * an unhealthy core never answers.
     */
    public void close() {
        MooTransport transport = this.transport;
        if (transport != null) {
            transport.close();
        }
        finishClose("closed locally");
    }

    /**
     * Tears the connection down because it is broken or misbehaving.
     *
     * @param reason short human-readable cause, e.g. {@code "watchdog: no traffic for 30s"}
     */
    public void abort(String reason) {
        failConnection(reason);
    }

    @Override
    public void onFrame(byte[] frame) {
        lastReceivedNanos = nanoClock.getAsLong();
        synchronized (stateLock) {
            if (closed) {
                return;
            }
        }
        MooMessage message;
        try {
            message = MooCodec.decode(frame);
        } catch (MooDecodeException e) {
            logger.warn("Closing connection: received undecodable frame: {}", e.getMessage());
            failConnection("undecodable frame");
            return;
        }
        if (message.getVerb() == MooVerb.REQUEST) {
            dispatchIncomingRequest(message);
        } else {
            dispatchResponse(message);
        }
    }

    @Override
    public void onClosed(@Nullable String reason) {
        String failReason = this.failReason;
        finishClose(failReason != null ? failReason : reason);
    }

    private void dispatchIncomingRequest(MooMessage message) {
        boolean quiet = LOGGING_QUIET.equals(message.getHeaders().get(HEADER_LOGGING));
        if (quiet) {
            logger.trace("Core request: {}", message);
        } else {
            logger.debug("Core request: {}", message);
        }
        MooIncomingRequest request = new MooIncomingRequest(this, message);
        MooIncomingRequestHandler handler = services.get(request.getService());
        try {
            if (handler == null) {
                logger.debug("Core requested unprovided service, answering InvalidRequest: {}", message);
                JsonObject error = new JsonObject();
                error.addProperty("error", "unknown service: " + request.getService());
                request.sendComplete(MooRpcResponse.NAME_INVALID_REQUEST, error);
            } else {
                handler.handle(request);
            }
        } catch (IOException e) {
            logger.debug("Closing connection: failed to answer core request {}: {}", message, e.getMessage());
            failConnection("send failed: " + e.getMessage());
        } catch (RuntimeException e) {
            // a broken provided-service handler is our bug; the connection can live on without the reply
            logger.warn("Handler for core request {} failed", message, e);
        }
    }

    private void dispatchResponse(MooMessage message) {
        MooRpcCallback callback;
        boolean closedMeanwhile;
        synchronized (stateLock) {
            if (message.getVerb() == MooVerb.COMPLETE) {
                callback = pendingExchanges.remove(message.getRequestId());
            } else {
                callback = pendingExchanges.get(message.getRequestId());
            }
            closedMeanwhile = closed;
        }
        if (callback == null && closedMeanwhile) {
            // a local close flushed the exchange while this frame was already in flight; nothing is wrong
            return;
        }
        if (callback == null) {
            // first-party behaviour: a response we cannot place means the peers disagree about the
            // conversation's state, and the only safe continuation is a fresh connection
            logger.warn("Closing connection: response for unknown request id: {}", message);
            failConnection("response for unknown request id " + message.getRequestId());
            return;
        }
        try {
            callback.onResponse(new MooRpcResponse(message));
        } catch (RuntimeException e) {
            logger.warn("Closing connection: response callback failed for {}", message, e);
            failConnection("response callback failed");
        }
    }

    private void failConnection(String reason) {
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            if (failReason == null) {
                failReason = reason;
            }
        }
        MooTransport transport = this.transport;
        if (transport != null) {
            transport.abort();
        }
        finishClose(reason);
    }

    /** Runs the close sequence exactly once; later calls (e.g. the transport's own close event) are no-ops. */
    private void finishClose(@Nullable String reason) {
        List<MooRpcCallback> orphaned;
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            closed = true;
            orphaned = new ArrayList<>(pendingExchanges.values());
            pendingExchanges.clear();
        }
        for (MooRpcCallback callback : orphaned) {
            try {
                callback.onConnectionLost();
            } catch (RuntimeException e) {
                logger.warn("Connection-lost callback failed", e);
            }
        }
        closedListener.onConnectionClosed(reason);
    }

    private MooTransport requireTransport() throws IOException {
        MooTransport transport = this.transport;
        if (transport == null) {
            throw new IOException("transport not attached");
        }
        return transport;
    }
}
