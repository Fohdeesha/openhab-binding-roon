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
package org.openhab.binding.roon.internal.session;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.rpc.MooIncomingRequest;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcCallback;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcConnection;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcException;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcResponse;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransport;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportConnector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * One connection's Roon lifecycle: connect, learn the core's identity, register, then stay registered.
 *
 * <p>
 * The wire sequence, validated live against a production core: {@code registry:1/info} answers immediately and
 * without authorization; its {@code core_id} both keys the persisted token and verifies that the address we
 * dialed still belongs to the configured core. {@code registry:1/register} follows — and from that moment the
 * core sends a {@code ping:1/ping} request every 2 seconds, which this session answers. Approval by a human (or
 * a valid token) yields {@code CONTINUE Registered}; the register exchange never completes, staying open so the
 * core can push a new {@code Registered} — possibly with a new token — at any time. A terminal
 * {@code COMPLETE} on it is a rejection.
 *
 * <p>
 * Liveness is judged by received MOO traffic only. A core that has been fed a bad frame keeps the socket open
 * but goes mute — it answers nothing, not even a WebSocket close handshake — so socket state and transport-level
 * pong replies prove nothing. Because a healthy core pings every 2 seconds once registration is underway,
 * {@link #WATCHDOG_TIMEOUT_SECONDS} of silence is conclusive, and the watchdog then tears the connection down.
 * The transport-level pings this session sends every {@link #KEEPALIVE_PERIOD_SECONDS} keep NAT and idle
 * timeouts at bay; they are not the liveness signal.
 *
 * <p>
 * A session is single-use: once {@link RoonSessionListener#onEnded} has fired, reconnecting means opening a new
 * session.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonCoreSession implements RoonSession {

    /** Abort after this much received-traffic silence. Generous next to the core's 2-second ping cadence. */
    public static final int WATCHDOG_TIMEOUT_SECONDS = 30;
    private static final int WATCHDOG_PERIOD_SECONDS = 5;
    /** Transport-level (WebSocket) ping cadence, matching the first-party client. */
    public static final int KEEPALIVE_PERIOD_SECONDS = 10;

    private final Logger logger = LoggerFactory.getLogger(RoonCoreSession.class);

    private final @Nullable String expectedCoreId;
    private final RoonTokenSource tokenSource;
    private final String displayVersion;
    private final RoonSessionListener listener;
    private final ScheduledExecutorService scheduler;
    private final LongSupplier nanoClock;
    private final long watchdogTimeoutNanos;
    private final long watchdogPeriodMillis;
    private final long keepalivePeriodMillis;

    private final MooRpcConnection rpc;
    private final AtomicBoolean ended = new AtomicBoolean();
    // each side numbers its own subscriptions; the key only identifies the subscription to unsubscribe_* later
    private final AtomicInteger subscriptionKeys = new AtomicInteger();

    // until start() succeeds, the ended event is held back so that a failed open() reports through its
    // exception alone; an end that races start() is delivered when start() arms the session
    private final Object armLock = new Object();
    private boolean armed; // guarded by armLock
    private @Nullable Runnable suppressedEnd; // guarded by armLock
    private volatile @Nullable MooTransport transport;
    private volatile @Nullable ScheduledFuture<?> watchdogTask;
    private volatile @Nullable ScheduledFuture<?> keepaliveTask;
    private volatile @Nullable RoonCoreInfo coreInfo;
    private volatile boolean registered;

    private RoonCoreSession(@Nullable String expectedCoreId, RoonTokenSource tokenSource, String displayVersion,
            RoonSessionListener listener, ScheduledExecutorService scheduler, LongSupplier nanoClock,
            long watchdogTimeoutNanos, long watchdogPeriodMillis, long keepalivePeriodMillis) {
        this.expectedCoreId = expectedCoreId;
        this.tokenSource = tokenSource;
        this.displayVersion = displayVersion;
        this.listener = listener;
        this.scheduler = scheduler;
        this.nanoClock = nanoClock;
        this.watchdogTimeoutNanos = watchdogTimeoutNanos;
        this.watchdogPeriodMillis = watchdogPeriodMillis;
        this.keepalivePeriodMillis = keepalivePeriodMillis;
        this.rpc = new MooRpcConnection(nanoClock, this::onConnectionClosed);
    }

    /**
     * Connects to a core and starts the session with the standard timings.
     *
     * <p>
     * If this throws, nothing was started and no listener event will fire. Once it returns, the session is live
     * and will fire {@link RoonSessionListener#onEnded} exactly once, whenever it ends.
     *
     * @param connector opens the transport
     * @param host host name or IP address of the core
     * @param port port of the core's HTTP API
     * @param expectedCoreId the configured core id to verify against, or {@code null} to accept any core
     * @param tokenSource supplies the persisted token once the core's id is known
     * @param displayVersion the version string shown for this extension in Roon
     * @param listener receives the session's events
     * @param scheduler runs the watchdog and keepalive
     * @return the live session
     * @throws IOException if connecting or the initial request fails
     */
    public static RoonCoreSession open(MooTransportConnector connector, String host, int port,
            @Nullable String expectedCoreId, RoonTokenSource tokenSource, String displayVersion,
            RoonSessionListener listener, ScheduledExecutorService scheduler) throws IOException {
        return open(connector, host, port, expectedCoreId, tokenSource, displayVersion, listener, scheduler,
                System::nanoTime, TimeUnit.SECONDS.toNanos(WATCHDOG_TIMEOUT_SECONDS),
                TimeUnit.SECONDS.toMillis(WATCHDOG_PERIOD_SECONDS),
                TimeUnit.SECONDS.toMillis(KEEPALIVE_PERIOD_SECONDS));
    }

    /**
     * Connects with explicit timings and clock; the variant tests use to keep time deterministic.
     * See {@link #open(MooTransportConnector, String, int, String, RoonTokenSource, String, RoonSessionListener,
     * ScheduledExecutorService)} for the contract.
     */
    static RoonCoreSession open(MooTransportConnector connector, String host, int port, @Nullable String expectedCoreId,
            RoonTokenSource tokenSource, String displayVersion, RoonSessionListener listener,
            ScheduledExecutorService scheduler, LongSupplier nanoClock, long watchdogTimeoutNanos,
            long watchdogPeriodMillis, long keepalivePeriodMillis) throws IOException {
        RoonCoreSession session = new RoonCoreSession(expectedCoreId, tokenSource, displayVersion, listener, scheduler,
                nanoClock, watchdogTimeoutNanos, watchdogPeriodMillis, keepalivePeriodMillis);
        session.start(connector, host, port);
        return session;
    }

    private void start(MooTransportConnector connector, String host, int port) throws IOException {
        rpc.registerService(RoonExtension.SERVICE_PING, this::handlePingRequest);
        MooTransport transport = connector.connect(host, port, rpc);
        this.transport = transport;
        rpc.attach(transport);
        try {
            rpc.sendRequest(RoonExtension.SERVICE_REGISTRY, "info", null, new MooRpcCallback() {
                @Override
                public void onResponse(MooRpcResponse response) {
                    handleInfoResponse(response);
                }

                @Override
                public void onConnectionLost() {
                    // the connection-closed path ends the session
                }
            });
        } catch (IOException e) {
            // the caller learns of the failure through this exception; end silently and tear down
            endSession(RoonSessionEndReason.CONNECTION_LOST, "initial request failed");
            rpc.close();
            throw e;
        }
        watchdogTask = scheduler.scheduleWithFixedDelay(this::watchdogTick, watchdogPeriodMillis, watchdogPeriodMillis,
                TimeUnit.MILLISECONDS);
        keepaliveTask = scheduler.scheduleWithFixedDelay(this::keepaliveTick, keepalivePeriodMillis,
                keepalivePeriodMillis, TimeUnit.MILLISECONDS);
        Runnable pendingEnd;
        synchronized (armLock) {
            armed = true;
            pendingEnd = suppressedEnd;
            suppressedEnd = null;
        }
        // the connection may have died between connect and here; its held-back end event is delivered now
        if (pendingEnd != null) {
            pendingEnd.run();
        }
        if (ended.get()) {
            // an end that raced the scheduling above found the task fields still empty and cancelled nothing;
            // without this the periodic tasks would tick as no-ops on the scheduler forever
            cancel(watchdogTask);
            cancel(keepaliveTask);
        }
    }

    /** Returns the core's identity, known once the info response has arrived. */
    @Override
    public @Nullable RoonCoreInfo getCoreInfo() {
        return coreInfo;
    }

    /** Returns whether the core currently has us registered. */
    @Override
    public boolean isRegistered() {
        return registered && !ended.get();
    }

    /** Returns whether the session has ended. */
    @Override
    public boolean isEnded() {
        return ended.get();
    }

    /**
     * Opens an exchange with the core; the API the service layers (transport, browse, image) build on.
     *
     * @param service the target service, e.g. {@code com.roonlabs.transport:2}
     * @param name the endpoint name within the service
     * @param body the JSON body, or {@code null} for a bodyless request
     * @param callback receives every response of the exchange
     * @throws IOException if the session cannot send
     */
    @Override
    public void request(String service, String name, @Nullable JsonObject body, MooRpcCallback callback)
            throws IOException {
        rpc.sendRequest(service, name, body, callback);
    }

    /**
     * Opens a subscription: a {@code subscribe_<name>} exchange that stays open and streams
     * {@code CONTINUE Subscribed} followed by {@code CONTINUE Changed} events. See
     * {@link RoonSession#subscribe}.
     */
    @Override
    public RoonSubscription subscribe(String service, String name, @Nullable JsonObject args, MooRpcCallback callback)
            throws IOException {
        int key = subscriptionKeys.getAndIncrement();
        JsonObject body = args == null ? new JsonObject() : args.deepCopy();
        body.addProperty("subscription_key", key);
        rpc.sendRequest(service, "subscribe_" + name, body, callback);
        return new Subscription(service, name, key);
    }

    /** Ends the session deliberately. Idempotent; {@code onEnded(LOCAL_CLOSE, ...)} fires if not already over. */
    @Override
    public void close() {
        endSession(RoonSessionEndReason.LOCAL_CLOSE, "closed");
        rpc.close();
    }

    private void handlePingRequest(MooIncomingRequest request) throws IOException {
        if ("ping".equals(request.getName())) {
            request.sendComplete(MooRpcResponse.NAME_SUCCESS, null);
        } else {
            JsonObject error = new JsonObject();
            error.addProperty("error", "unknown name: " + request.getService() + "/" + request.getName());
            request.sendComplete(MooRpcResponse.NAME_INVALID_REQUEST, error);
        }
    }

    private void handleInfoResponse(MooRpcResponse response) {
        if (!response.isComplete() || !response.isSuccess()) {
            fail("core info request answered " + response.getName());
            return;
        }
        JsonObject body;
        try {
            body = response.jsonBody();
        } catch (MooRpcException e) {
            fail("malformed core info: " + e.getMessage());
            return;
        }
        String coreId = body == null ? null : stringField(body, "core_id");
        if (body == null || coreId == null) {
            fail("core info carries no core_id");
            return;
        }
        RoonCoreInfo info = new RoonCoreInfo(coreId, stringField(body, "display_name"),
                stringField(body, "display_version"));
        this.coreInfo = info;

        String expectedCoreId = this.expectedCoreId;
        if (expectedCoreId != null && !expectedCoreId.equals(coreId)) {
            logger.debug("Connected core {} does not match configured id {}", info, expectedCoreId);
            endSession(RoonSessionEndReason.IDENTITY_MISMATCH,
                    "reached core " + coreId + " (" + info.getDisplayName() + ") instead of " + expectedCoreId);
            rpc.close();
            return;
        }

        String token = tokenSource.tokenFor(coreId);
        try {
            rpc.sendRequest(RoonExtension.SERVICE_REGISTRY, "register",
                    RoonExtension.registerBody(displayVersion, token), new MooRpcCallback() {
                        @Override
                        public void onResponse(MooRpcResponse registerResponse) {
                            handleRegisterResponse(registerResponse);
                        }

                        @Override
                        public void onConnectionLost() {
                            // the connection-closed path ends the session
                        }
                    });
        } catch (IOException e) {
            fail("sending register failed: " + e.getMessage());
            return;
        }
        notifyListener(() -> listener.onRegistrationPending(info, token != null));
    }

    private void handleRegisterResponse(MooRpcResponse response) {
        if (response.isComplete()) {
            // the register exchange is meant to stay open for the connection's life; a terminal answer is the
            // core turning us away (live-observed shape: bodyless "COMPLETE Unauthorized")
            registered = false;
            endSession(RoonSessionEndReason.REGISTRATION_REJECTED, "core answered register with " + response.getName());
            rpc.close();
            return;
        }
        if (!"Registered".equals(response.getName())) {
            logger.debug("Ignoring unrecognized notification on the register exchange: {}", response);
            return;
        }
        JsonObject body;
        try {
            body = response.jsonBody();
        } catch (MooRpcException e) {
            fail("malformed Registered body: " + e.getMessage());
            return;
        }
        String coreId = body == null ? null : stringField(body, "core_id");
        if (body == null || coreId == null) {
            fail("Registered carries no core_id");
            return;
        }
        RoonCoreInfo previous = this.coreInfo;
        if (previous != null && !previous.getCoreId().equals(coreId)) {
            fail("core changed identity from " + previous.getCoreId() + " to " + coreId);
            return;
        }
        RoonCoreInfo info = new RoonCoreInfo(coreId, stringField(body, "display_name"),
                stringField(body, "display_version"));
        this.coreInfo = info;
        String token = stringField(body, "token");
        if (token == null) {
            logger.warn("Core registered us without issuing a token; the next connection may need re-approval");
        }
        List<String> granted = new ArrayList<>();
        JsonElement grantedElement = body.get("provided_services");
        if (grantedElement != null && grantedElement.isJsonArray()) {
            for (JsonElement service : (JsonArray) grantedElement) {
                if (service.isJsonPrimitive()) {
                    granted.add(service.getAsString());
                }
            }
        }
        int httpPort = -1;
        JsonElement portElement = body.get("http_port");
        if (portElement != null && portElement.isJsonPrimitive() && portElement.getAsJsonPrimitive().isNumber()) {
            httpPort = portElement.getAsInt();
        }
        RoonRegistration registration = new RoonRegistration(info, token, granted, httpPort,
                stringField(body, "extension_host"));
        registered = true;
        logger.debug("Registered at core {}", info);
        notifyListener(() -> listener.onRegistered(this, registration));
    }

    // package-private so tests can tick deterministically with an injected clock
    void watchdogTick() {
        if (ended.get()) {
            return;
        }
        long silenceNanos = nanoClock.getAsLong() - rpc.getLastReceivedNanos();
        if (silenceNanos > watchdogTimeoutNanos) {
            logger.debug("Watchdog: no traffic for {}s, tearing the connection down",
                    TimeUnit.NANOSECONDS.toSeconds(silenceNanos));
            rpc.abort("watchdog: no traffic for " + TimeUnit.NANOSECONDS.toSeconds(silenceNanos) + "s");
        }
    }

    // package-private so tests can tick deterministically
    void keepaliveTick() {
        if (ended.get()) {
            return;
        }
        MooTransport transport = this.transport;
        if (transport == null) {
            return;
        }
        try {
            transport.sendPing();
        } catch (IOException e) {
            logger.debug("Keepalive ping failed: {}", e.getMessage());
            rpc.abort("keepalive send failed");
        }
    }

    private void onConnectionClosed(@Nullable String reason) {
        endSession(RoonSessionEndReason.CONNECTION_LOST, reason == null ? "connection closed" : reason);
    }

    /** Ends the session for a cause that already implies the connection is unusable. */
    private void fail(String detail) {
        endSession(RoonSessionEndReason.CONNECTION_LOST, detail);
        rpc.abort(detail);
    }

    private void endSession(RoonSessionEndReason reason, @Nullable String detail) {
        if (!ended.compareAndSet(false, true)) {
            return;
        }
        registered = false;
        cancel(watchdogTask);
        cancel(keepaliveTask);
        Runnable delivery = () -> notifyListener(() -> listener.onEnded(reason, detail));
        synchronized (armLock) {
            if (!armed) {
                suppressedEnd = delivery;
                return;
            }
        }
        delivery.run();
    }

    private void cancel(@Nullable ScheduledFuture<?> task) {
        if (task != null) {
            task.cancel(false);
        }
    }

    private void notifyListener(Runnable notification) {
        try {
            notification.run();
        } catch (RuntimeException e) {
            logger.warn("Session listener failed", e);
        }
    }

    private static @Nullable String stringField(JsonObject object, String name) {
        JsonElement element = object.get(name);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : null;
    }

    /**
     * One subscription's handle. Unsubscribing is best-effort: the stream also dies with the session, so once
     * sending fails or the session is over there is nothing left to do.
     *
     * @author Fohdeesha - Initial contribution
     */
    private final class Subscription implements RoonSubscription {

        private final String service;
        private final String name;
        private final int key;
        private final AtomicBoolean unsubscribed = new AtomicBoolean();

        Subscription(String service, String name, int key) {
            this.service = service;
            this.name = name;
            this.key = key;
        }

        @Override
        public void unsubscribe() {
            if (!unsubscribed.compareAndSet(false, true) || ended.get()) {
                return;
            }
            JsonObject body = new JsonObject();
            body.addProperty("subscription_key", key);
            try {
                rpc.sendRequest(service, "unsubscribe_" + name, body, new MooRpcCallback() {
                    @Override
                    public void onResponse(MooRpcResponse response) {
                        logger.debug("Unsubscribed from {}/{}: {}", service, name, response.getName());
                    }

                    @Override
                    public void onConnectionLost() {
                        // the subscription died with the connection, which is all unsubscribing wanted
                    }
                });
            } catch (IOException e) {
                logger.debug("Unsubscribing from {}/{} failed: {}", service, name, e.getMessage());
            }
        }
    }
}
