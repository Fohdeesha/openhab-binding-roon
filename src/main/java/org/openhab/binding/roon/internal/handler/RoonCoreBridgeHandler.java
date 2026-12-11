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
    private @Nullable String mismatchedAddress; // guarded by lock — where a different core has just answered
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
            mismatchedAddress = null;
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
            sessionGeneration++; // whatever a session opened before this point still reports is history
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
        String coreId = getThing().getProperties().get(RoonBindingConstants.CONFIG_UNIQUE_ID);
        if (coreId != null) {
            tokenStorage.remove(coreId);
        }
        updateStatus(ThingStatus.REMOVED);
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        // the Bridge has no channels
    }

    /**
     * Returns the mirror of the core's zones and outputs. The same instance for the handler's whole life:
     * consumers register their listeners once and see the state stream back in after every reconnect.
     */
    public RoonTransport getTransport() {
        return transport;
    }

    /** Returns the mirror of the core Bridge a zone or output Thing sits under, or {@code null} without one. */
    static @Nullable RoonTransport transportOf(@Nullable Bridge bridge) {
        return bridge != null && bridge.getHandler() instanceof RoonCoreBridgeHandler handler ? handler.getTransport()
                : null;
    }

    /**
     * Returns whether a zone or output Thing's Bridge is ONLINE with a session on its mirror — only then does a
     * zone or output missing from the mirror mean that the core does not report it.
     */
    static boolean isConnected(@Nullable Bridge bridge, RoonTransport transport) {
        return bridge != null && bridge.getStatus() == ThingStatus.ONLINE && transport.isAttached();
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
        String wrongAddress;
        synchronized (lock) {
            if (!running || session != null) {
                return;
            }
            if (connecting) {
                scheduleConnect(1); // a cycle from before a dispose()/initialize() bounce is still draining
                return;
            }
            connecting = true;
            pendingConnect = null;
            epoch = runEpoch;
            wrongAddress = mismatchedAddress;
            mismatchedAddress = null;
        }
        try {
            RoonCoreConfiguration config = getConfigAs(RoonCoreConfiguration.class);
            String uniqueId = config.uniqueIdOrNull();
            String host = config.hostOrNull();

            // a host that has just answered as a different core would only do so again: this cycle goes
            // straight to locating the core by its id, and the host gets its turn again in the one after
            if (host != null && !address(host, config.port).equals(wrongAddress)
                    && attempt(host, config.port, uniqueId, epoch)) {
                return;
            }
            if (uniqueId != null) {
                DiscoveredCore located = null;
                try {
                    located = locator.locate(uniqueId, REDISCOVERY_SWEEP);
                    if (located == null) {
                        recordError("core " + uniqueId + " did not answer discovery");
                    }
                } catch (IOException e) {
                    recordError("discovery failed: " + e.getMessage());
                }
                if (located != null && attempt(located.host(), located.httpPort(), uniqueId, epoch)) {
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
                if (!running) {
                    // dispose() released the opener while this cycle was still dialing; release whatever the cycle
                    // has made it provision since — under the lock, so that no initialize() slips in meanwhile and
                    // has the opener released under the feet of its own first connect
                    opener.dispose();
                }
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
        String address = address(host, port);
        logger.debug("Connecting to core at {}", address);
        RoonSession opened;
        try {
            opened = opener.open(host, port, expectedCoreId, this::tokenFor, new SessionEvents(generation, address));
        } catch (IOException | RuntimeException e) {
            logger.debug("Connecting to {} failed: {}", address, e.getMessage());
            recordError(address + ": " + e.getMessage());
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

    private static String address(String host, int port) {
        return host + ":" + port;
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

    private void onSessionEnded(int generation, String address, RoonSessionEndReason reason, @Nullable String detail) {
        boolean current;
        synchronized (lock) {
            endedThrough = Math.max(endedThrough, generation);
            current = running && generation == sessionGeneration;
            if (current) {
                session = null;
                if (reason == RoonSessionEndReason.IDENTITY_MISMATCH) {
                    mismatchedAddress = address;
                }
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
        // the representation property, as a property too: a Bridge set up by host alone has no uniqueId in its
        // configuration, and discovery would keep offering its core as a new one
        properties.put(RoonBindingConstants.CONFIG_UNIQUE_ID, info.getCoreId());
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
        public void onRegistered(RoonSession registeredSession, RoonCoreInfo coreInfo, @Nullable String token) {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            if (token != null) {
                // on every Registered, not just the first: the core may reassign the token at any time
                tokenStorage.put(coreInfo.getCoreId(), token);
            }
            synchronized (lock) {
                consecutiveRejections = 0;
                ignoreStoredToken = false;
                backoffIndex = 0;
            }
            updateCoreProperties(coreInfo, address);
            logger.debug("Registered with core {} at {}", coreInfo, address);
            // subscriptions do not survive a reconnect, so the mirror re-subscribes on every registration; on a
            // repeat Registered of the same session, attach is a no-op (and it refuses a session already ended)
            transport.attach(registeredSession);
            // the session can end while this Registered is being delivered — on another thread, or inside the
            // attach above, when a subscribe's send finds the connection gone; that end has shown the Bridge
            // OFFLINE and scheduled the reconnect, and ONLINE must not overwrite it
            if (!registeredSession.isEnded() && isCurrentGeneration(generation)) {
                updateStatus(ThingStatus.ONLINE);
            }
        }

        @Override
        public void onEnded(RoonSessionEndReason reason, @Nullable String detail) {
            onSessionEnded(generation, address, reason, detail);
        }
    }
}
