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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;
import org.openhab.binding.roon.internal.protocol.moo.MooVerb;
import org.openhab.binding.roon.internal.protocol.rpc.FakeMooTransport;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcCallback;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcResponse;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link RoonCoreSession}, driving a scripted core over an in-memory transport. The scripted frames
 * mirror the shapes captured live: {@code info} answers instantly, the core pings every 2 seconds from the
 * moment {@code register} is received, {@code Registered} arrives as a never-completing {@code CONTINUE}, and
 * the core's error responses are bodyless.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonCoreSessionTest {

    private static final String CORE_ID = "11111111-2222-3333-4444-555555555555";
    private static final String TOKEN = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    private static final String NEW_TOKEN = "ffffffff-0000-1111-2222-333333333333";
    private static final long HOUR_MILLIS = TimeUnit.HOURS.toMillis(1);

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final AtomicLong clock = new AtomicLong(TimeUnit.HOURS.toNanos(100));
    private final RecordingListener listener = new RecordingListener();

    private @Nullable FakeMooTransport transportField;
    private @Nullable String storedToken;

    @AfterEach
    public void tearDown() {
        scheduler.shutdownNow();
    }

    /** Collects every session event. */
    private static class RecordingListener implements RoonSessionListener {
        final List<Boolean> pendingWithToken = new ArrayList<>();
        final List<RoonCoreInfo> pendingCores = new ArrayList<>();
        final List<RoonSession> registeredSessions = new ArrayList<>();
        final List<RoonCoreInfo> registeredCores = new ArrayList<>();
        final List<@Nullable String> registeredTokens = new ArrayList<>();
        final List<RoonSessionEndReason> endReasons = new ArrayList<>();
        final List<@Nullable String> endDetails = new ArrayList<>();

        @Override
        public void onRegistrationPending(RoonCoreInfo coreInfo, boolean withToken) {
            pendingCores.add(coreInfo);
            pendingWithToken.add(withToken);
        }

        @Override
        public void onRegistered(RoonSession session, RoonCoreInfo coreInfo, @Nullable String token) {
            registeredSessions.add(session);
            registeredCores.add(coreInfo);
            registeredTokens.add(token);
        }

        @Override
        public void onEnded(RoonSessionEndReason reason, @Nullable String detail) {
            endReasons.add(reason);
            endDetails.add(detail);
        }
    }

    private RoonCoreSession open(@Nullable String expectedCoreId) throws IOException {
        return RoonCoreSession.open((host, port, transportListener) -> {
            FakeMooTransport created = new FakeMooTransport(transportListener);
            transportField = created;
            return created;
        }, "192.168.1.25", 9330, expectedCoreId, coreId -> storedToken, "9.9.9", listener, scheduler, clock::get,
                TimeUnit.SECONDS.toNanos(30), HOUR_MILLIS, HOUR_MILLIS);
    }

    private FakeMooTransport transport() {
        return Objects.requireNonNull(transportField);
    }

    private void coreAnswersInfo() {
        transport().deliver(MooMessage.complete("Success").requestId(0).jsonBody("{\"core_id\":\"" + CORE_ID
                + "\",\"display_name\":\"Test Core\"," + "\"display_version\":\"2.71 (build 1683) production\"}")
                .build());
    }

    private void coreRegisters(String token) {
        // http_port is a JSON number and Registered is a CONTINUE — both live-observed facts
        transport().deliver(MooMessage.continuation("Registered").requestId(1)
                .jsonBody("{\"core_id\":\"" + CORE_ID + "\",\"display_name\":\"Test Core\","
                        + "\"display_version\":\"2.71 (build 1683) production\",\"token\":\"" + token + "\","
                        + "\"provided_services\":[\"com.roonlabs.transport:2\",\"com.roonlabs.image:1\","
                        + "\"com.roonlabs.browse:1\"],\"http_port\":9330,\"extension_host\":\"192.168.1.10\"}")
                .build());
    }

    private JsonObject sentRegisterBody() throws Exception {
        MooMessage register = transport().sent(1);
        assertEquals(MooVerb.REQUEST, register.getVerb());
        assertEquals("com.roonlabs.registry:1", register.getService());
        assertEquals("register", register.getName());
        assertEquals(1, register.getRequestId());
        return JsonParser.parseString(String.valueOf(register.bodyAsUtf8())).getAsJsonObject();
    }

    @Test
    public void freshRegistrationRunsInfoRegisterPingsAndRegistered() throws Exception {
        RoonCoreSession session = open(null);

        // the session's first move is the info request
        MooMessage info = transport().sent(0);
        assertEquals("com.roonlabs.registry:1", info.getService());
        assertEquals("info", info.getName());
        assertEquals(0, info.getRequestId());

        coreAnswersInfo();

        // the register body carries this binding's full identity and service lists, and no token
        JsonObject body = sentRegisterBody();
        assertEquals("org.openhab.binding.roon", body.get("extension_id").getAsString());
        assertEquals("openHAB Roon Binding", body.get("display_name").getAsString());
        assertEquals("9.9.9", body.get("display_version").getAsString());
        assertEquals("Fohdeesha", body.get("publisher").getAsString());
        assertEquals("jon@fohdeesha.com", body.get("email").getAsString());
        JsonArray required = body.get("required_services").getAsJsonArray();
        assertEquals(3, required.size());
        assertEquals("com.roonlabs.transport:2", required.get(0).getAsString());
        assertEquals("com.roonlabs.browse:1", required.get(1).getAsString());
        assertEquals("com.roonlabs.image:1", required.get(2).getAsString());
        assertEquals(0, body.get("optional_services").getAsJsonArray().size());
        JsonArray provided = body.get("provided_services").getAsJsonArray();
        assertEquals(1, provided.size());
        assertEquals("com.roonlabs.ping:1", provided.get(0).getAsString());
        assertNull(body.get("token"));

        assertEquals(List.of(false), listener.pendingWithToken);
        assertEquals(CORE_ID, listener.pendingCores.get(0).getCoreId());
        assertTrue(listener.registeredTokens.isEmpty());

        // from the moment register is received the core pings every 2 seconds; the answer must be the exact
        // bodyless COMPLETE Success the live core accepted continuously
        transport().deliver(
                MooMessage.request("com.roonlabs.ping:1", "ping").requestId(1).header("Logging", "quiet").build());
        assertArrayEquals("MOO/1 COMPLETE Success\nRequest-Id: 1\n\n".getBytes(StandardCharsets.UTF_8),
                transport().sentFrames.get(2));

        coreRegisters(TOKEN);

        assertEquals(List.of(TOKEN), listener.registeredTokens);
        assertEquals(CORE_ID, listener.registeredCores.get(0).getCoreId());
        assertEquals("Test Core", listener.registeredCores.get(0).getDisplayName());
        // the registered event names the session it is about, so consumers never guess
        assertEquals(List.of(session), listener.registeredSessions);
        assertTrue(listener.endReasons.isEmpty());
    }

    @Test
    public void storedTokenIsPresentedAndConfirmedSilently() throws Exception {
        storedToken = TOKEN;
        open(CORE_ID);
        coreAnswersInfo();

        assertEquals(TOKEN, sentRegisterBody().get("token").getAsString());
        assertEquals(List.of(true), listener.pendingWithToken);

        coreRegisters(TOKEN);
        assertEquals(List.of(TOKEN), listener.registeredTokens);
    }

    @Test
    public void everyRegisteredIsDeliveredBecauseTheTokenCanChange() throws Exception {
        storedToken = TOKEN;
        open(CORE_ID);
        coreAnswersInfo();
        coreRegisters(TOKEN);
        coreRegisters(NEW_TOKEN);

        assertEquals(List.of(TOKEN, NEW_TOKEN), listener.registeredTokens);
        assertTrue(listener.endReasons.isEmpty());
    }

    @Test
    public void aRegisteredWithoutATokenIsStillDelivered() throws Exception {
        open(CORE_ID);
        coreAnswersInfo();
        transport().deliver(MooMessage.continuation("Registered").requestId(1)
                .jsonBody("{\"core_id\":\"" + CORE_ID + "\"}").build());

        assertEquals(1, listener.registeredTokens.size());
        assertNull(listener.registeredTokens.get(0));
        assertTrue(listener.endReasons.isEmpty());
    }

    @Test
    public void noEventFollowsAnEndThatTheRegisterSendBroughtAbout() throws Exception {
        open(CORE_ID);
        // the transport reports a failed write by closing, on the writing thread: the register send itself
        // ends the session, and the info handler that sent it is still on the stack afterwards
        transport().onNextSend = () -> transport().deliverClosed("connection reset (test)");
        coreAnswersInfo();

        assertEquals(List.of(RoonSessionEndReason.CONNECTION_LOST), listener.endReasons);
        assertTrue(listener.pendingWithToken.isEmpty(), "onEnded is the terminal event; nothing may follow it");
    }

    @Test
    public void unrecognizedContinueOnRegisterIsToleratedAndRegisteredStillLands() throws Exception {
        open(CORE_ID);
        coreAnswersInfo();
        transport().deliver(MooMessage.continuation("SomethingNew").requestId(1).jsonBody("{\"x\":1}").build());

        assertTrue(listener.registeredTokens.isEmpty());
        assertTrue(listener.endReasons.isEmpty());

        coreRegisters(TOKEN);
        assertEquals(List.of(TOKEN), listener.registeredTokens);
    }

    @Test
    public void wrongCoreEndsWithIdentityMismatchBeforeRegistering() throws Exception {
        RoonCoreSession session = open("99999999-8888-7777-6666-555555555555");
        coreAnswersInfo();

        assertEquals(List.of(RoonSessionEndReason.IDENTITY_MISMATCH), listener.endReasons);
        // no register request went out — only the info request was ever sent
        assertEquals(1, transport().sentFrames.size());
        assertTrue(transport().closeCalled);
        assertTrue(session.isEnded());
        assertTrue(listener.pendingWithToken.isEmpty());
    }

    @Test
    public void registerRejectionEndsTheSession() throws Exception {
        storedToken = TOKEN;
        open(CORE_ID);
        coreAnswersInfo();
        // the live core's error responses are bodyless
        transport().deliver(MooMessage.complete("Unauthorized").requestId(1).build());

        assertEquals(List.of(RoonSessionEndReason.REGISTRATION_REJECTED), listener.endReasons);
        assertTrue(String.valueOf(listener.endDetails.get(0)).contains("Unauthorized"));
        assertTrue(transport().closeCalled);
    }

    @Test
    public void failedInfoEndsTheSession() throws Exception {
        open(null);
        transport().deliver(MooMessage.complete("InvalidRequest").requestId(0).build());

        assertEquals(List.of(RoonSessionEndReason.CONNECTION_LOST), listener.endReasons);
        assertTrue(String.valueOf(listener.endDetails.get(0)).contains("InvalidRequest"));
    }

    @Test
    public void malformedInfoBodyEndsTheSession() throws Exception {
        open(null);
        transport().deliver(MooMessage.complete("Success").requestId(0).jsonBody("{broken").build());

        assertEquals(List.of(RoonSessionEndReason.CONNECTION_LOST), listener.endReasons);
        assertTrue(transport().abortCalled);
    }

    @Test
    public void registeredWithDifferentCoreIdEndsTheSession() throws Exception {
        open(null);
        coreAnswersInfo();
        transport().deliver(MooMessage.continuation("Registered").requestId(1)
                .jsonBody("{\"core_id\":\"99999999-8888-7777-6666-555555555555\",\"token\":\"" + TOKEN + "\"}")
                .build());

        assertEquals(List.of(RoonSessionEndReason.CONNECTION_LOST), listener.endReasons);
        assertTrue(String.valueOf(listener.endDetails.get(0)).contains("identity"));
    }

    @Test
    public void unknownNameOnThePingServiceIsAnsweredWithInvalidRequest() throws Exception {
        open(null);
        transport().deliver(MooMessage.request("com.roonlabs.ping:1", "pong").requestId(5).build());

        MooMessage reply = transport().lastSent();
        assertEquals(MooVerb.COMPLETE, reply.getVerb());
        assertEquals("InvalidRequest", reply.getName());
        assertEquals(5, reply.getRequestId());
        JsonObject error = JsonParser.parseString(String.valueOf(reply.bodyAsUtf8())).getAsJsonObject();
        assertEquals("unknown name: com.roonlabs.ping:1/pong", error.get("error").getAsString());
        assertTrue(listener.endReasons.isEmpty());
    }

    @Test
    public void watchdogEndsASilentSession() throws Exception {
        RoonCoreSession session = open(null);
        coreAnswersInfo();

        // fresh traffic: the watchdog stays quiet
        clock.addAndGet(TimeUnit.SECONDS.toNanos(20));
        session.watchdogTick();
        assertTrue(listener.endReasons.isEmpty());

        // silence past the limit: the connection is torn down without a close handshake
        clock.addAndGet(TimeUnit.SECONDS.toNanos(11));
        session.watchdogTick();
        assertEquals(List.of(RoonSessionEndReason.CONNECTION_LOST), listener.endReasons);
        assertTrue(String.valueOf(listener.endDetails.get(0)).contains("watchdog"));
        assertTrue(transport().abortCalled);
        assertTrue(session.isEnded());
    }

    @Test
    public void trafficResetsTheWatchdog() throws Exception {
        RoonCoreSession session = open(null);
        coreAnswersInfo();

        clock.addAndGet(TimeUnit.SECONDS.toNanos(29));
        transport().deliver(
                MooMessage.request("com.roonlabs.ping:1", "ping").requestId(1).header("Logging", "quiet").build());
        clock.addAndGet(TimeUnit.SECONDS.toNanos(29));
        session.watchdogTick();

        assertTrue(listener.endReasons.isEmpty());
    }

    @Test
    public void keepaliveSendsTransportPingsAndTheirFailureEndsTheSession() throws Exception {
        RoonCoreSession session = open(null);
        session.keepaliveTick();
        assertEquals(1, transport().pingsSent.get());
        assertTrue(listener.endReasons.isEmpty());

        transport().failSends = true;
        session.keepaliveTick();
        assertEquals(List.of(RoonSessionEndReason.CONNECTION_LOST), listener.endReasons);
        assertTrue(String.valueOf(listener.endDetails.get(0)).contains("keepalive"));
    }

    @Test
    public void remoteCloseEndsTheSessionOnce() throws Exception {
        RoonCoreSession session = open(null);
        coreAnswersInfo();
        transport().deliverClosed("connection reset");
        transport().deliverClosed("connection reset again");

        assertEquals(List.of(RoonSessionEndReason.CONNECTION_LOST), listener.endReasons);
        assertEquals("connection reset", listener.endDetails.get(0));
        assertTrue(session.isEnded());
    }

    @Test
    public void localCloseEndsExactlyOnceWithLocalClose() throws Exception {
        RoonCoreSession session = open(null);
        coreAnswersInfo();
        coreRegisters(TOKEN);

        session.close();
        session.close();
        transport().deliverClosed("late transport event");

        assertEquals(List.of(RoonSessionEndReason.LOCAL_CLOSE), listener.endReasons);
        assertTrue(transport().closeCalled);
        assertTrue(session.isEnded());
    }

    @Test
    public void requestsFlowAfterRegistration() throws Exception {
        RoonCoreSession session = open(null);
        coreAnswersInfo();
        coreRegisters(TOKEN);

        List<MooRpcResponse> responses = new ArrayList<>();
        session.request("com.roonlabs.transport:2", "get_zones", null, new MooRpcCallback() {
            @Override
            public void onResponse(MooRpcResponse response) {
                responses.add(response);
            }

            @Override
            public void onConnectionLost() {
            }
        });

        MooMessage sent = transport().lastSent();
        assertEquals("com.roonlabs.transport:2", sent.getService());
        assertEquals("get_zones", sent.getName());
        assertEquals(2, sent.getRequestId());

        transport().deliver(MooMessage.complete("Success").requestId(2).jsonBody("{\"zones\":[]}").build());
        assertEquals(1, responses.size());
        assertTrue(responses.get(0).isSuccess());
    }

    @Test
    public void subscriptionsGetDistinctKeysAndStreamResponses() throws Exception {
        RoonCoreSession session = open(null);
        coreAnswersInfo();
        coreRegisters(TOKEN);

        List<MooRpcResponse> responses = new ArrayList<>();
        MooRpcCallback recording = new MooRpcCallback() {
            @Override
            public void onResponse(MooRpcResponse response) {
                responses.add(response);
            }

            @Override
            public void onConnectionLost() {
            }
        };
        session.subscribe("com.roonlabs.transport:2", "zones", recording);
        MooMessage first = transport().lastSent();
        assertEquals("com.roonlabs.transport:2", first.getService());
        assertEquals("subscribe_zones", first.getName());
        assertEquals(2, first.getRequestId());
        assertEquals("{\"subscription_key\":0}", first.bodyAsUtf8());

        session.subscribe("com.roonlabs.transport:2", "outputs", recording);
        MooMessage second = transport().lastSent();
        assertEquals("subscribe_outputs", second.getName());
        assertEquals(3, second.getRequestId());
        assertEquals("{\"subscription_key\":1}", second.bodyAsUtf8());

        // the exchange never completes: Subscribed first, then any number of Changed events
        transport().deliver(MooMessage.continuation("Subscribed").requestId(2).jsonBody("{\"zones\":[]}").build());
        transport().deliver(MooMessage.continuation("Changed").requestId(2).jsonBody("{\"zones_removed\":[]}").build());
        assertEquals(2, responses.size());
        assertEquals("Subscribed", responses.get(0).getName());
        assertEquals("Changed", responses.get(1).getName());
    }

    @Test
    public void failedConnectThrowsAndStaysSilent() {
        assertThrows(IOException.class, () -> RoonCoreSession.open((host, port, transportListener) -> {
            throw new IOException("no route (test)");
        }, "192.0.2.1", 9330, null, coreId -> null, "9.9.9", listener, scheduler, clock::get,
                TimeUnit.SECONDS.toNanos(30), HOUR_MILLIS, HOUR_MILLIS));

        assertTrue(listener.endReasons.isEmpty());
        assertTrue(listener.pendingWithToken.isEmpty());
    }

    @Test
    public void failedInitialSendThrowsAndStaysSilent() {
        assertThrows(IOException.class, () -> RoonCoreSession.open((host, port, transportListener) -> {
            FakeMooTransport created = new FakeMooTransport(transportListener);
            created.failSends = true;
            transportField = created;
            return created;
        }, "192.168.1.25", 9330, null, coreId -> null, "9.9.9", listener, scheduler, clock::get,
                TimeUnit.SECONDS.toNanos(30), HOUR_MILLIS, HOUR_MILLIS));

        assertTrue(listener.endReasons.isEmpty());
        assertTrue(transport().closeCalled);
    }

    @Test
    public void connectionDyingDuringSetupStillReportsTheEnd() throws Exception {
        // the transport dies the instant the first request is written — before open() has returned
        RoonCoreSession session = RoonCoreSession.open((host, port, transportListener) -> {
            FakeMooTransport created = new FakeMooTransport(transportListener);
            transportField = created;
            created.onNextSend = () -> created.deliverClosed("died during setup");
            return created;
        }, "192.168.1.25", 9330, null, coreId -> null, "9.9.9", listener, scheduler, clock::get,
                TimeUnit.SECONDS.toNanos(30), HOUR_MILLIS, HOUR_MILLIS);

        assertTrue(session.isEnded());
        assertEquals(List.of(RoonSessionEndReason.CONNECTION_LOST), listener.endReasons);
        assertEquals("died during setup", listener.endDetails.get(0));
    }

    @Test
    public void connectionDyingDuringSetupLeavesNoPeriodicTasksBehind() throws Exception {
        // the end runs before the watchdog and keepalive exist, so it cancels nothing — the tasks scheduled
        // right after must not stay live, or every died-at-birth reconnect attempt leaks two of them forever
        RecordingScheduler recordingScheduler = new RecordingScheduler();
        try {
            RoonCoreSession session = RoonCoreSession.open((host, port, transportListener) -> {
                FakeMooTransport created = new FakeMooTransport(transportListener);
                transportField = created;
                created.onNextSend = () -> created.deliverClosed("died during setup");
                return created;
            }, "192.168.1.25", 9330, null, coreId -> null, "9.9.9", listener, recordingScheduler, clock::get,
                    TimeUnit.SECONDS.toNanos(30), HOUR_MILLIS, HOUR_MILLIS);

            assertTrue(session.isEnded());
            assertEquals(2, recordingScheduler.fixedDelayTasks.size(),
                    "the watchdog and the keepalive are expected to have been scheduled");
            for (ScheduledFuture<?> task : recordingScheduler.fixedDelayTasks) {
                assertTrue(task.isCancelled(), "a periodic task outlived its already-ended session");
            }
        } finally {
            recordingScheduler.shutdownNow();
        }
    }

    /** A real scheduler that records the futures of the fixed-delay tasks handed to it. */
    private static class RecordingScheduler extends ScheduledThreadPoolExecutor {
        final List<ScheduledFuture<?>> fixedDelayTasks = new CopyOnWriteArrayList<>();

        RecordingScheduler() {
            super(1);
        }

        @Override
        @NonNullByDefault({}) // the JDK superclass constrains no parameters, so the override must not either
        public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay, long delay,
                TimeUnit unit) {
            ScheduledFuture<?> future = super.scheduleWithFixedDelay(command, initialDelay, delay, unit);
            fixedDelayTasks.add(future);
            return future;
        }
    }
}
