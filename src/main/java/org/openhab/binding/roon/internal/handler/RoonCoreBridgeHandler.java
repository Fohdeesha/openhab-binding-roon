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
package org.openhab.binding.roon.internal.handler;

import java.io.IOException;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.RoonBindingConstants;
import org.openhab.binding.roon.internal.api.RoonTransport;
import org.openhab.binding.roon.internal.discovery.RoonCoreLocator;
import org.openhab.binding.roon.internal.discovery.RoonZoneDiscoveryService;
import org.openhab.binding.roon.internal.protocol.sood.DiscoveredCore;
import org.openhab.binding.roon.internal.session.RoonCoreInfo;
import org.openhab.binding.roon.internal.session.RoonRegistration;
import org.openhab.binding.roon.internal.session.RoonSession;
import org.openhab.binding.roon.internal.session.RoonSessionEndReason;
import org.openhab.binding.roon.internal.session.RoonSessionListener;
import org.openhab.binding.roon.internal.session.RoonSessionOpener;
import org.openhab.core.storage.Storage;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseBridgeHandler;
import org.openhab.core.thing.binding.ThingHandlerService;
import org.openhab.core.types.Command;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handler of the {@code roon:core} Bridge: keeps one registered session with the configured core alive.
 *
 * <p>
 * Connecting is asynchronous and never blocks {@link #initialize()}; first-time registration can wait
 * indefinitely for a human to approve the extension in Roon, which the Bridge shows as
 * {@code OFFLINE / CONFIGURATION_PENDING}. The core is dialed at its configured host first; when that is not
 * configured or does not lead to the configured core, the core is located on the network by its id. Every lost
 * session is replaced after a growing backoff, re-registering each time — the token, persisted per core id on
 * every {@code Registered}, makes that silent.
 *
 * <p>
 * If the core rejects registration repeatedly, the stored token is presumed dead and one fresh, token-less
 * registration is attempted — that path needs the human approval step again, but recovers on its own where
 * retrying a dead token never would. The stored token is only replaced, never deleted, until a new
 * {@code Registered} supersedes it.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonCoreBridgeHandler extends BaseBridgeHandler {

    private static final Duration REDISCOVERY_SWEEP = Duration.ofSeconds(4);
    private static final int REJECTIONS_BEFORE_FRESH_REGISTRATION = 3;

    private final Logger logger = LoggerFactory.getLogger(RoonCoreBridgeHandler.class);

    private final RoonSessionOpener opener;
    private final RoonCoreLocator locator;
    private final Storage<String> tokenStorage;
    /** Mirrors the registered session's zones and outputs; zone/output handlers and discovery feed off it. */
    private final RoonTransport transport = new RoonTransport();

    /** Reconnect delays; the last value repeats. Not final so that tests can shrink the waits. */
    long[] backoffSeconds = { 1, 2, 5, 10, 30, 60 };

    private final Object lock = new Object();
    private @Nullable RoonSession session; // guarded by lock
    private @Nullable ScheduledFuture<?> pendingConnect; // guarded by lock
    private boolean running; // guarded by lock — true between initialize() and dispose()
    private boolean connecting; // guarded by lock — a connect cycle is in progress
    private int runEpoch; // guarded by lock — bumped by initialize() and dispose(); see connectCycle()
    private int sessionGeneration; // guarded by lock — the latest attempt's number
    private int endedThrough; // guarded by lock — the highest generation whose session has already ended
    private int backoffIndex; // guarded by lock
    private int consecutiveRejections; // guarded by lock
    private boolean ignoreStoredToken; // guarded by lock
    private @Nullable String lastError; // guarded by lock

    public RoonCoreBridgeHandler(Bridge bridge, RoonSessionOpener opener, RoonCoreLocator locator,
            Storage<String> tokenStorage) {
        super(bridge);
        this.opener = opener;
        this.locator = locator;
        this.tokenStorage = tokenStorage;
    }

    @Override
    public void initialize() {
        RoonCoreConfiguration config = getConfigAs(RoonCoreConfiguration.class);
        if (config.uniqueIdOrNull() == null && config.hostOrNull() == null) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                    "Configure the core's id (use discovery) or its host address");
            return;
        }
        synchronized (lock) {
            running = true;
            runEpoch++;
            backoffIndex = 0;
            consecutiveRejections = 0;
            ignoreStoredToken = false;
            lastError = null;
        }
        updateStatus(ThingStatus.UNKNOWN);
        scheduleConnect(0);
    }

    @Override
    public void dispose() {
        RoonSession sessionToClose;
        ScheduledFuture<?> connectToCancel;
        synchronized (lock) {
            running = false;
            runEpoch++;
            connectToCancel = pendingConnect;
            pendingConnect = null;
            sessionToClose = session;
            session = null;
        }
        if (connectToCancel != null) {
            connectToCancel.cancel(false);
        }
        if (sessionToClose != null) {
            sessionToClose.close();
        }
        transport.detach();
        opener.dispose();
    }

    @Override
    public Collection<Class<? extends ThingHandlerService>> getServices() {
        return List.of(RoonZoneDiscoveryService.class);
    }

    @Override
    public void handleRemoval() {
        // with the Bridge gone, its registration token would be orphaned; a re-added Bridge registers afresh
        String coreId = getThing().getProperties().get(RoonBindingConstants.PROPERTY_CORE_ID);
        if (coreId != null) {
            tokenStorage.remove(coreId);
        }
        updateStatus(ThingStatus.REMOVED);
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        // the Bridge has no channels
    }

    /** Returns the session to talk to the core with, or {@code null} while not registered. */
    public @Nullable RoonSession getSession() {
        synchronized (lock) {
            RoonSession session = this.session;
            return session != null && session.isRegistered() ? session : null;
        }
    }

    /**
     * Returns the mirror of the core's zones and outputs. The same instance for the handler's whole life:
     * consumers register their listeners once and see the state stream back in after every reconnect.
     */
    public RoonTransport getTransport() {
        return transport;
    }

    private void scheduleConnect(long delaySeconds) {
        synchronized (lock) {
            if (!running) {
                return;
            }
            ScheduledFuture<?> existing = pendingConnect;
            if (existing != null) {
                existing.cancel(false);
            }
            pendingConnect = scheduler.schedule(this::connectCycle, delaySeconds, TimeUnit.SECONDS);
        }
    }

    /**
     * One attempt to get a session up: the configured host first, then the core's discovered address. Runs on
     * the scheduler and may block for the connect and discovery timeouts; never concurrently with itself.
     *
     * <p>
     * The cycle acts only while the epoch it started under is still current. A cycle can outlive its epoch: a
     * configuration change bounces the handler through {@code dispose()} and {@code initialize()} while a cycle
     * is blocked in a connect or discovery timeout, and such a cycle must neither adopt a session opened under
     * the old configuration nor write status for the new epoch. The new epoch's own cycle, finding the old one
     * still draining, retries shortly instead of giving up — nothing else would reschedule it.
     */
    private void connectCycle() {
        int epoch;
        synchronized (lock) {
            if (!running || session != null) {
                return;
            }
            if (connecting) {
                epoch = -1; // a cycle from before a dispose()/initialize() bounce is still draining
            } else {
                connecting = true;
                pendingConnect = null;
                epoch = runEpoch;
            }
        }
        if (epoch < 0) {
            scheduleConnect(1);
            return;
        }
        try {
            RoonCoreConfiguration config = getConfigAs(RoonCoreConfiguration.class);
            String uniqueId = config.uniqueIdOrNull();
            String host = config.hostOrNull();

            if (host != null && attempt(host, config.port, uniqueId, epoch)) {
                return;
            }
            if (uniqueId != null) {
                DiscoveredCore located = null;
                try {
                    located = locator.locate(uniqueId, REDISCOVERY_SWEEP);
                } catch (IOException e) {
                    recordError("discovery failed: " + e.getMessage());
                }
                if (located == null) {
                    recordError("core " + uniqueId + " did not answer discovery");
                } else if (attempt(located.getHost(), located.getHttpPort(), uniqueId, epoch)) {
                    return;
                }
            }
            reportFailedCycle(epoch, null);
        } catch (RuntimeException e) {
            // the reconnect loop is fed only by this method scheduling its successor; an escaping exception
            // would end it silently, leaving the Bridge OFFLINE forever with no retry
            logger.warn("Connect cycle failed unexpectedly", e);
            reportFailedCycle(epoch, "unexpected failure: " + e.getMessage());
        } finally {
            synchronized (lock) {
                connecting = false;
            }
        }
    }

    /** Ends a cycle that got no session up: report the collected failure detail and schedule the next cycle. */
    private void reportFailedCycle(int epoch, @Nullable String overridingDetail) {
        String detail;
        synchronized (lock) {
            if (!running || epoch != runEpoch) {
                return; // the current epoch runs its own cycles and owns the status
            }
            detail = overridingDetail != null ? overridingDetail : lastError;
        }
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                detail == null ? "Cannot reach the Roon core" : detail);
        scheduleConnect(nextBackoffSeconds());
    }

    /**
     * Tries one address. Returns {@code true} when the cycle should stop — a session is up, or its immediate
     * end has already scheduled the follow-up, or the cycle's epoch is over — and {@code false} when the next
     * candidate should be tried.
     */
    private boolean attempt(String host, int port, @Nullable String expectedCoreId, int epoch) {
        int generation;
        synchronized (lock) {
            if (!running || epoch != runEpoch) {
                return true;
            }
            generation = ++sessionGeneration;
        }
        logger.debug("Connecting to core at {}:{}", host, port);
        RoonSession opened;
        try {
            opened = opener.open(host, port, expectedCoreId, this::tokenFor,
                    new SessionEvents(generation, host + ":" + port));
        } catch (IOException | RuntimeException e) {
            logger.debug("Connecting to {}:{} failed: {}", host, port, e.getMessage());
            recordError(host + ":" + port + ": " + e.getMessage());
            return false;
        }
        boolean staleMeanwhile;
        synchronized (lock) {
            staleMeanwhile = !running || epoch != runEpoch;
            if (!staleMeanwhile && endedThrough < generation) {
                session = opened;
            }
            // an ended generation needs no storing: its end event has already run the reconnect policy
        }
        if (staleMeanwhile) {
            // opened after a dispose(), or under a configuration this handler no longer runs
            opened.close();
        }
        return true;
    }

    private @Nullable String tokenFor(String coreId) {
        synchronized (lock) {
            if (ignoreStoredToken) {
                logger.debug("Registering without the stored token after {} rejections", consecutiveRejections);
                return null;
            }
        }
        return tokenStorage.get(coreId);
    }

    private void recordError(String detail) {
        synchronized (lock) {
            lastError = detail;
        }
    }

    private long nextBackoffSeconds() {
        synchronized (lock) {
            long delay = backoffSeconds[Math.min(backoffIndex, backoffSeconds.length - 1)];
            if (backoffIndex < backoffSeconds.length) {
                backoffIndex++;
            }
            return delay;
        }
    }

    private void onSessionEnded(int generation, RoonSessionEndReason reason, @Nullable String detail) {
        boolean current;
        synchronized (lock) {
            endedThrough = Math.max(endedThrough, generation);
            current = running && generation == sessionGeneration;
            if (current) {
                session = null;
            }
        }
        if (current) {
            // the session's zones and outputs went with it; serving them stale is the classic reference bug
            transport.detach();
        }
        if (!current || reason == RoonSessionEndReason.LOCAL_CLOSE) {
            return;
        }
        logger.debug("Session ended ({}): {}", reason, detail);
        switch (reason) {
            case REGISTRATION_REJECTED:
                boolean freshNext;
                synchronized (lock) {
                    consecutiveRejections++;
                    if (consecutiveRejections >= REJECTIONS_BEFORE_FRESH_REGISTRATION) {
                        ignoreStoredToken = true;
                    }
                    freshNext = ignoreStoredToken;
                }
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                        "The core rejected the registration" + (freshNext
                                ? "; re-registering as new, which needs approval in Roon under Settings → Extensions"
                                : ""));
                break;
            case IDENTITY_MISMATCH:
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                        detail == null ? "Reached a different core than configured" : detail);
                break;
            default:
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                        detail == null ? "Connection lost" : detail);
                break;
        }
        scheduleConnect(nextBackoffSeconds());
    }

    private boolean isCurrentGeneration(int generation) {
        synchronized (lock) {
            return running && generation == sessionGeneration;
        }
    }

    private void updateCoreProperties(RoonCoreInfo info, String address) {
        Map<String, String> properties = editProperties();
        properties.put(RoonBindingConstants.PROPERTY_CORE_ID, info.getCoreId());
        properties.put(RoonBindingConstants.PROPERTY_LAST_SEEN_ADDRESS, address);
        String displayName = info.getDisplayName();
        if (displayName != null) {
            properties.put(RoonBindingConstants.PROPERTY_DISPLAY_NAME, displayName);
        }
        String displayVersion = info.getDisplayVersion();
        if (displayVersion != null) {
            properties.put(RoonBindingConstants.PROPERTY_DISPLAY_VERSION, displayVersion);
        }
        updateProperties(properties);
    }

    /**
     * One session's events, tagged with the generation that opened it so that a late event from a replaced
     * session cannot disturb the current one.
     *
     * @author Fohdeesha - Initial contribution
     */
    private class SessionEvents implements RoonSessionListener {

        private final int generation;
        private final String address;

        SessionEvents(int generation, String address) {
            this.generation = generation;
            this.address = address;
        }

        @Override
        public void onRegistrationPending(RoonCoreInfo coreInfo, boolean withToken) {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            updateCoreProperties(coreInfo, address);
            if (withToken) {
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_PENDING,
                        "Confirming the registration with the core");
            } else {
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_PENDING,
                        "Waiting for approval: enable \"openHAB Roon Binding\" in Roon under Settings → Extensions");
            }
        }

        @Override
        public void onRegistered(RoonSession registeredSession, RoonRegistration registration) {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            String coreId = registration.getCoreInfo().getCoreId();
            String token = registration.getToken();
            if (token != null) {
                // on every Registered, not just the first: the core may reassign the token at any time
                tokenStorage.put(coreId, token);
            }
            synchronized (lock) {
                consecutiveRejections = 0;
                ignoreStoredToken = false;
                backoffIndex = 0;
            }
            updateCoreProperties(registration.getCoreInfo(), address);
            logger.debug("Registered with core {} at {}", registration.getCoreInfo(), address);
            // the session can end on another thread while this Registered is still being delivered; re-checking
            // right before acting keeps a just-died session from briefly showing ONLINE (the attach itself also
            // refuses a session that has already ended)
            if (!isCurrentGeneration(generation)) {
                return;
            }
            // subscriptions do not survive a reconnect, so the mirror re-subscribes on every registration;
            // on a repeat Registered of the same session, attach is a no-op
            transport.attach(registeredSession);
            updateStatus(ThingStatus.ONLINE);
        }

        @Override
        public void onEnded(RoonSessionEndReason reason, @Nullable String detail) {
            onSessionEnded(generation, reason, detail);
        }
    }
}
