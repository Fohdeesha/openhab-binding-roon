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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.roon.internal.RoonBindingConstants;
import org.openhab.binding.roon.internal.discovery.RoonCoreLocator;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcCallback;
import org.openhab.binding.roon.internal.protocol.sood.DiscoveredCore;
import org.openhab.binding.roon.internal.session.RoonCoreInfo;
import org.openhab.binding.roon.internal.session.RoonSession;
import org.openhab.binding.roon.internal.session.RoonSessionEndReason;
import org.openhab.binding.roon.internal.session.RoonSessionListener;
import org.openhab.binding.roon.internal.session.RoonSessionOpener;
import org.openhab.binding.roon.internal.session.RoonTokenSource;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.storage.Storage;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;

import com.google.gson.JsonObject;

/**
 * Tests for {@link RoonCoreBridgeHandler}: config validation, the host-then-discovery connect order, status
 * mapping, token persistence, the reconnect policy, and cleanup.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonCoreBridgeHandlerTest {

    private static final String CORE_ID = "11111111-2222-3333-4444-555555555555";
    private static final String TOKEN = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    private static final long WAIT_SECONDS = 10;

    private final Bridge bridge = mock(Bridge.class);
    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
    private final List<ThingStatusInfo> statuses = new CopyOnWriteArrayList<>();
    private final FakeOpener opener = new FakeOpener();
    private final FakeLocator locator = new FakeLocator();
    private final InMemoryStorage tokenStorage = new InMemoryStorage();

    private @Nullable RoonCoreBridgeHandler handlerField;

    /** One recorded call to {@link FakeOpener#open}. */
    private static class OpenCall {
        final String host;
        final int port;
        final @Nullable String expectedCoreId;
        final RoonTokenSource tokenSource;
        final RoonSessionListener listener;
        final @Nullable FakeSession session;

        OpenCall(String host, int port, @Nullable String expectedCoreId, RoonTokenSource tokenSource,
                RoonSessionListener listener, @Nullable FakeSession session) {
            this.host = host;
            this.port = port;
            this.expectedCoreId = expectedCoreId;
            this.tokenSource = tokenSource;
            this.listener = listener;
            this.session = session;
        }

        /** The session this call opened; only success-path tests may ask for it. */
        FakeSession openedSession() {
            FakeSession session = this.session;
            if (session == null) {
                throw new IllegalStateException("this open call failed; it opened no session");
            }
            return session;
        }
    }

    private static class FakeSession implements RoonSession {
        volatile boolean closed;
        final List<String> subscriptions = new CopyOnWriteArrayList<>();
        /** When set, runs inside the next {@link #subscribe} — the way a send can end a session on its thread. */
        volatile @Nullable Runnable onNextSubscribe;

        @Override
        public boolean isEnded() {
            return closed;
        }

        @Override
        public void request(String service, String name, @Nullable JsonObject body, MooRpcCallback callback) {
        }

        @Override
        public void subscribe(String service, String name, MooRpcCallback callback) {
            subscriptions.add(service + "/" + name);
            Runnable hook = onNextSubscribe;
            if (hook != null) {
                onNextSubscribe = null;
                hook.run();
            }
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static class FakeOpener implements RoonSessionOpener {
        final BlockingQueue<OpenCall> calls = new LinkedBlockingQueue<>();
        // scripted before the events that trigger connect cycles; consumed by one cycle at a time
        final Deque<IOException> failures = new ConcurrentLinkedDeque<>();
        final Deque<RuntimeException> runtimeFailures = new ConcurrentLinkedDeque<>();
        final AtomicInteger disposeCount = new AtomicInteger();
        /** When set, the next {@link #open} blocks on it (after announcing itself) before proceeding. */
        volatile @Nullable CountDownLatch openGate;
        final CountDownLatch openBlocked = new CountDownLatch(1);
        /** When set, the next successful {@link #open} reports a registration with this token before it returns. */
        volatile @Nullable String earlyRegistrationToken;

        @Override
        public RoonSession open(String host, int port, @Nullable String expectedCoreId, RoonTokenSource tokenSource,
                RoonSessionListener listener) throws IOException {
            CountDownLatch gate = openGate;
            if (gate != null) {
                openGate = null;
                openBlocked.countDown();
                try {
                    gate.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted (test)");
                }
            }
            if (!failures.isEmpty()) {
                calls.add(new OpenCall(host, port, expectedCoreId, tokenSource, listener, null));
                throw failures.removeFirst();
            }
            if (!runtimeFailures.isEmpty()) {
                calls.add(new OpenCall(host, port, expectedCoreId, tokenSource, listener, null));
                throw runtimeFailures.removeFirst();
            }
            FakeSession session = new FakeSession();
            String earlyToken = earlyRegistrationToken;
            if (earlyToken != null) {
                earlyRegistrationToken = null;
                listener.onRegistered(session, coreInfo(), earlyToken);
            }
            calls.add(new OpenCall(host, port, expectedCoreId, tokenSource, listener, session));
            return session;
        }

        @Override
        public void dispose() {
            disposeCount.incrementAndGet();
        }
    }

    private static class FakeLocator implements RoonCoreLocator {
        final List<String> lookups = new CopyOnWriteArrayList<>();
        volatile @Nullable DiscoveredCore answer;
        volatile @Nullable IOException failure;

        @Override
        public @Nullable DiscoveredCore locate(String uniqueId, Duration timeout) throws IOException {
            lookups.add(uniqueId);
            IOException failure = this.failure;
            if (failure != null) {
                throw failure;
            }
            return answer;
        }
    }

    private static class InMemoryStorage implements Storage<String> {
        private final Map<String, @Nullable String> map = new HashMap<>();

        @Override
        public synchronized @Nullable String put(String key, @Nullable String value) {
            return map.put(key, value);
        }

        @Override
        public synchronized @Nullable String remove(String key) {
            return map.remove(key);
        }

        @Override
        public synchronized boolean containsKey(String key) {
            return map.containsKey(key);
        }

        @Override
        public synchronized @Nullable String get(String key) {
            return map.get(key);
        }

        @Override
        public synchronized Collection<String> getKeys() {
            return new ArrayList<>(map.keySet());
        }

        @Override
        public synchronized Collection<@Nullable String> getValues() {
            return new ArrayList<>(map.values());
        }
    }

    @AfterEach
    public void tearDown() {
        RoonCoreBridgeHandler handler = handlerField;
        if (handler != null) {
            handler.dispose();
        }
    }

    private RoonCoreBridgeHandler createHandler(Map<String, Object> config) {
        when(bridge.getUID()).thenReturn(new ThingUID(RoonBindingConstants.THING_TYPE_CORE, "test"));
        when(bridge.getConfiguration()).thenReturn(new Configuration(config));
        when(bridge.getProperties()).thenReturn(Map.of());
        doAnswer(invocation -> {
            statuses.add(invocation.getArgument(1));
            return null;
        }).when(callback).statusUpdated(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(ThingStatusInfo.class));
        RoonCoreBridgeHandler handler = new RoonCoreBridgeHandler(bridge, opener, locator, tokenStorage);
        handler.backoffSeconds = new long[] { 0 };
        handler.setCallback(callback);
        handlerField = handler;
        return handler;
    }

    private OpenCall awaitOpen() throws InterruptedException {
        OpenCall call = opener.calls.poll(WAIT_SECONDS, TimeUnit.SECONDS);
        assertNotNull(call, "expected a connection attempt");
        return call;
    }

    private void awaitCondition(String description, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        fail("timed out waiting for: " + description);
    }

    private void awaitStatus(ThingStatus status, @Nullable ThingStatusDetail detail) throws InterruptedException {
        awaitCondition("status " + status + "/" + detail, () -> statuses.stream()
                .anyMatch(info -> info.getStatus() == status && (detail == null || info.getStatusDetail() == detail)));
    }

    private static RoonCoreInfo coreInfo() {
        return new RoonCoreInfo(CORE_ID, "Test Core", "2.71 (build 1683) production");
    }

    @Test
    public void missingConfigurationGoesToConfigurationErrorWithoutConnecting() throws Exception {
        createHandler(Map.of()).initialize();

        awaitStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR);
        assertNull(opener.calls.poll(300, TimeUnit.MILLISECONDS));
    }

    @Test
    public void hostOnlyConnectsToTheHostAndRegistrationDrivesTheStatus() throws Exception {
        createHandler(Map.of("host", "192.168.1.25")).initialize();

        awaitStatus(ThingStatus.UNKNOWN, null);
        OpenCall call = awaitOpen();
        assertEquals("192.168.1.25", call.host);
        assertEquals(9330, call.port);
        assertNull(call.expectedCoreId);

        call.listener.onRegistrationPending(coreInfo(), false);
        awaitStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_PENDING);

        call.listener.onRegistered(call.openedSession(), coreInfo(), TOKEN);
        awaitStatus(ThingStatus.ONLINE, null);
        assertEquals(TOKEN, tokenStorage.get(CORE_ID));
    }

    @Test
    public void uniqueIdOnlyLocatesTheCoreAndVerifiesItsIdentity() throws Exception {
        locator.answer = new DiscoveredCore(CORE_ID, "10.0.0.5", 9331, "Test Core", "2.71");
        createHandler(Map.of("uniqueId", CORE_ID)).initialize();

        OpenCall call = awaitOpen();
        assertEquals(List.of(CORE_ID), locator.lookups);
        assertEquals("10.0.0.5", call.host);
        assertEquals(9331, call.port);
        assertEquals(CORE_ID, call.expectedCoreId);
    }

    @Test
    public void unreachableHostFallsBackToDiscoveryByUniqueId() throws Exception {
        opener.failures.add(new IOException("connection refused (test)"));
        locator.answer = new DiscoveredCore(CORE_ID, "10.0.0.6", 9330, "Test Core", "2.71");
        createHandler(Map.of("host", "192.168.1.25", "uniqueId", CORE_ID)).initialize();

        OpenCall first = awaitOpen();
        assertEquals("192.168.1.25", first.host);
        assertNull(first.session);

        OpenCall second = awaitOpen();
        assertEquals("10.0.0.6", second.host);
        assertEquals(CORE_ID, second.expectedCoreId);
        assertNotNull(second.session);
    }

    @Test
    public void failedCycleReportsCommunicationErrorAndRetries() throws Exception {
        opener.failures.add(new IOException("connection refused (test)"));
        createHandler(Map.of("host", "192.168.1.25")).initialize();

        awaitOpen();
        awaitStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        // with the test backoff of zero the next attempt follows immediately
        assertNotNull(awaitOpen().session);
    }

    @Test
    public void lostSessionReconnectsAndRecovers() throws Exception {
        createHandler(Map.of("host", "192.168.1.25")).initialize();
        OpenCall first = awaitOpen();
        first.listener.onRegistered(first.openedSession(), coreInfo(), TOKEN);
        awaitStatus(ThingStatus.ONLINE, null);

        first.listener.onEnded(RoonSessionEndReason.CONNECTION_LOST, "watchdog: no traffic for 31s");
        awaitStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);

        OpenCall second = awaitOpen();
        second.listener.onRegistered(second.openedSession(), coreInfo(), TOKEN);
        awaitCondition("online again", () -> statuses.get(statuses.size() - 1).getStatus() == ThingStatus.ONLINE);
    }

    @Test
    public void repeatedRejectionsRetryWithoutTheStoredTokenButKeepIt() throws Exception {
        tokenStorage.put(CORE_ID, TOKEN);
        createHandler(Map.of("host", "192.168.1.25")).initialize();

        for (int i = 0; i < 3; i++) {
            OpenCall call = awaitOpen();
            assertEquals(TOKEN, call.tokenSource.tokenFor(CORE_ID), "attempt " + i + " should present the token");
            call.listener.onEnded(RoonSessionEndReason.REGISTRATION_REJECTED,
                    "core answered register with Unauthorized");
        }

        OpenCall fresh = awaitOpen();
        assertNull(fresh.tokenSource.tokenFor(CORE_ID), "after repeated rejections the token is not presented");
        // the stored token is never deleted, only superseded
        assertEquals(TOKEN, tokenStorage.get(CORE_ID));

        // a successful fresh registration stores the new token and re-arms the stored-token path
        fresh.listener.onRegistered(fresh.openedSession(), coreInfo(), "99999999-9999-9999-9999-999999999999");
        awaitStatus(ThingStatus.ONLINE, null);
        assertEquals("99999999-9999-9999-9999-999999999999", tokenStorage.get(CORE_ID));
        awaitCondition("token used again", () -> fresh.tokenSource.tokenFor(CORE_ID) != null);
    }

    @Test
    public void identityMismatchGoesStraightToDiscovery() throws Exception {
        locator.answer = new DiscoveredCore(CORE_ID, "10.0.0.7", 9330, "Test Core", "2.71");
        createHandler(Map.of("host", "192.168.1.25", "uniqueId", CORE_ID)).initialize();

        OpenCall first = awaitOpen();
        assertEquals("192.168.1.25", first.host);
        // the host answers — as another core, and it would again: only discovery can find the right one
        first.listener.onEnded(RoonSessionEndReason.IDENTITY_MISMATCH, "reached another core");
        awaitStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);

        OpenCall relocated = awaitOpen();
        assertEquals("10.0.0.7", relocated.host);
        assertEquals(List.of(CORE_ID), locator.lookups);

        // the host is passed over once, not for good: the cycle after gives it its turn again
        relocated.listener.onEnded(RoonSessionEndReason.CONNECTION_LOST, "gone");
        assertEquals("192.168.1.25", awaitOpen().host);
    }

    @Test
    public void eventsFromAReplacedSessionAreIgnored() throws Exception {
        createHandler(Map.of("host", "192.168.1.25")).initialize();
        OpenCall first = awaitOpen();
        first.listener.onEnded(RoonSessionEndReason.CONNECTION_LOST, "gone");
        OpenCall second = awaitOpen();

        // the old session speaks up late; nothing may happen
        first.listener.onRegistered(first.openedSession(), coreInfo(), TOKEN);
        assertNull(tokenStorage.get(CORE_ID));
        assertTrue(statuses.stream().noneMatch(info -> info.getStatus() == ThingStatus.ONLINE));

        second.listener.onRegistered(second.openedSession(), coreInfo(), TOKEN);
        awaitStatus(ThingStatus.ONLINE, null);
    }

    @Test
    public void disposeClosesTheSessionAndTheOpener() throws Exception {
        RoonCoreBridgeHandler handler = createHandler(Map.of("host", "192.168.1.25"));
        handler.initialize();
        OpenCall call = awaitOpen();
        FakeSession session = call.session;
        assertNotNull(session);

        handler.dispose();
        // the open can return a moment after awaitOpen() saw it; then the cycle closes the session itself
        awaitCondition("the session is closed", () -> session.closed);
        assertTrue(opener.disposeCount.get() >= 1);
        assertNull(opener.calls.poll(300, TimeUnit.MILLISECONDS), "no reconnect after dispose");
    }

    @Test
    public void removalDeletesTheStoredToken() throws Exception {
        tokenStorage.put(CORE_ID, TOKEN);
        RoonCoreBridgeHandler handler = createHandler(Map.of("host", "192.168.1.25"));
        when(bridge.getProperties()).thenReturn(Map.of(RoonBindingConstants.CONFIG_UNIQUE_ID, CORE_ID));

        handler.handleRemoval();

        assertNull(tokenStorage.get(CORE_ID));
        awaitStatus(ThingStatus.REMOVED, null);
    }

    @Test
    public void aCycleSpanningADisposeInitializeBounceCannotInstallItsStaleSession() throws Exception {
        // a configuration change bounces the handler through dispose() and initialize() while a connect cycle
        // is blocked in its connect timeout; that cycle ran under the old configuration and must not win
        CountDownLatch gate = new CountDownLatch(1);
        opener.openGate = gate;
        RoonCoreBridgeHandler handler = createHandler(Map.of("host", "192.168.1.25"));
        handler.initialize();
        assertTrue(opener.openBlocked.await(WAIT_SECONDS, TimeUnit.SECONDS), "expected the first open in flight");

        handler.dispose();
        handler.initialize();
        gate.countDown();

        // the pre-bounce cycle's session is closed, never adopted
        OpenCall stale = awaitOpen();
        FakeSession staleSession = stale.session;
        assertNotNull(staleSession);
        awaitCondition("the stale session is closed", () -> staleSession.closed);

        // and the post-bounce epoch still gets its own working connection
        OpenCall fresh = awaitOpen();
        fresh.listener.onRegistered(fresh.openedSession(), coreInfo(), TOKEN);
        awaitStatus(ThingStatus.ONLINE, null);
    }

    @Test
    public void aStaleSessionRegisteringBeforeItsOpenReturnsLeavesNoTrace() throws Exception {
        // a quick core answers info and register before open() has even returned; when a dispose()/initialize()
        // bounce overtook that connect meanwhile, those early events speak for the old configuration
        CountDownLatch gate = new CountDownLatch(1);
        opener.openGate = gate;
        opener.earlyRegistrationToken = TOKEN;
        RoonCoreBridgeHandler handler = createHandler(Map.of("host", "192.168.1.25"));
        handler.initialize();
        assertTrue(opener.openBlocked.await(WAIT_SECONDS, TimeUnit.SECONDS), "expected the first open in flight");

        handler.dispose();
        handler.initialize();
        gate.countDown();

        FakeSession staleSession = awaitOpen().openedSession();
        awaitCondition("the stale session is closed", () -> staleSession.closed);
        assertNull(tokenStorage.get(CORE_ID));
        assertTrue(staleSession.subscriptions.isEmpty(), "the mirror must not subscribe on a stale session");
        assertTrue(statuses.stream().noneMatch(info -> info.getStatus() == ThingStatus.ONLINE));

        OpenCall fresh = awaitOpen();
        fresh.listener.onRegistered(fresh.openedSession(), coreInfo(), TOKEN);
        awaitStatus(ThingStatus.ONLINE, null);
    }

    @Test
    public void aCycleOutlivingDisposeReleasesTheOpenerOnItsWayOut() throws Exception {
        // dispose() releases the opener while a connect is still in flight; anything that connect makes the
        // opener provision afterwards would stay allocated for good if the cycle did not release it again
        CountDownLatch gate = new CountDownLatch(1);
        opener.openGate = gate;
        RoonCoreBridgeHandler handler = createHandler(Map.of("host", "192.168.1.25"));
        handler.initialize();
        assertTrue(opener.openBlocked.await(WAIT_SECONDS, TimeUnit.SECONDS), "expected the first open in flight");

        handler.dispose();
        assertEquals(1, opener.disposeCount.get());
        gate.countDown();

        FakeSession lateSession = awaitOpen().openedSession();
        awaitCondition("the late session is closed", () -> lateSession.closed);
        awaitCondition("the opener is released again", () -> opener.disposeCount.get() == 2);
    }

    @Test
    public void aSessionEndingWhileItsRegistrationIsDeliveredLeavesTheBridgeOffline() throws Exception {
        createHandler(Map.of("host", "192.168.1.25")).initialize();
        OpenCall call = awaitOpen();
        FakeSession session = call.openedSession();
        // the connection dies inside the attach: a subscribe's send finds it gone and ends the session on the
        // very thread that is delivering the Registered
        session.onNextSubscribe = () -> {
            session.closed = true;
            call.listener.onEnded(RoonSessionEndReason.CONNECTION_LOST, "connection reset (test)");
        };

        call.listener.onRegistered(session, coreInfo(), TOKEN);

        assertTrue(statuses.stream().noneMatch(info -> info.getStatus() == ThingStatus.ONLINE),
                "the end has shown the Bridge OFFLINE, and a dead session must not turn it ONLINE again");
        assertEquals(TOKEN, tokenStorage.get(CORE_ID), "the token it carried is kept all the same");
    }

    @Test
    public void theCoreIdBecomesTheRepresentationPropertySoDiscoveryRecognisesTheBridge() throws Exception {
        // a Bridge set up by host alone has no uniqueId in its configuration; without the property, discovery
        // would keep offering the same core as a new one
        createHandler(Map.of("host", "192.168.1.25")).initialize();
        OpenCall call = awaitOpen();
        call.listener.onRegistrationPending(coreInfo(), false);

        verify(bridge).setProperty(RoonBindingConstants.CONFIG_UNIQUE_ID, CORE_ID);
    }

    @Test
    public void aDiscoveryFailureIsReportedAsSuch() throws Exception {
        locator.failure = new IOException("no usable network interface (test)");
        createHandler(Map.of("uniqueId", CORE_ID)).initialize();

        awaitCondition("the failure detail", () -> statuses.stream().anyMatch(info -> {
            String description = info.getDescription();
            return description != null && description.contains("no usable network interface (test)");
        }));
    }

    @Test
    public void aRuntimeFailureInAConnectAttemptStillSchedulesTheRetry() throws Exception {
        // the reconnect loop is fed only by each cycle scheduling the next; an unchecked exception out of the
        // opener (e.g. a client that refuses new connections) must not end it silently
        opener.runtimeFailures.add(new IllegalStateException("client shut down (test)"));
        createHandler(Map.of("host", "192.168.1.25")).initialize();

        OpenCall failed = awaitOpen();
        assertNull(failed.session);
        awaitStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);

        OpenCall retried = awaitOpen();
        retried.listener.onRegistered(retried.openedSession(), coreInfo(), TOKEN);
        awaitStatus(ThingStatus.ONLINE, null);
    }
}
