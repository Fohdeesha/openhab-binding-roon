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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;
import org.openhab.binding.roon.internal.protocol.moo.MooVerb;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link MooRpcConnection}: exchange bookkeeping, incoming request dispatch, and the fatal-on-confusion
 * rules mirrored from the first-party client.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class MooRpcConnectionTest {

    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final List<@Nullable String> closeReasons = new ArrayList<>();
    private final MooRpcConnection rpc = new MooRpcConnection(clock::get, reason -> closeReasons.add(reason));
    private final FakeMooTransport transport = new FakeMooTransport(rpc);

    private MooRpcConnection connected() {
        rpc.attach(transport);
        return rpc;
    }

    /** Collects everything an exchange delivers. */
    private static class RecordingCallback implements MooRpcCallback {
        final List<MooRpcResponse> responses = new ArrayList<>();
        final AtomicInteger lostCount = new AtomicInteger();

        @Override
        public void onResponse(MooRpcResponse response) {
            responses.add(response);
        }

        @Override
        public void onConnectionLost() {
            lostCount.incrementAndGet();
        }
    }

    @Test
    public void requestIdsCountUpFromZeroAndFramesAreWellFormed() throws Exception {
        connected();
        RecordingCallback callback = new RecordingCallback();
        JsonObject body = new JsonObject();
        body.addProperty("key", "value");

        assertEquals(0, rpc.sendRequest("com.roonlabs.registry:1", "info", null, callback));
        assertEquals(1, rpc.sendRequest("com.roonlabs.transport:2", "get_zones", body, callback));

        MooMessage first = transport.sent(0);
        assertEquals(MooVerb.REQUEST, first.getVerb());
        assertEquals("com.roonlabs.registry:1", first.getService());
        assertEquals("info", first.getName());
        assertEquals(0, first.getRequestId());
        assertFalse(first.hasBody());

        MooMessage second = transport.sent(1);
        assertEquals(1, second.getRequestId());
        assertTrue(second.hasJsonBody());
        assertEquals(body, JsonParser.parseString(String.valueOf(second.bodyAsUtf8())));
    }

    @Test
    public void callbackIsRegisteredBeforeTheRequestGoesOut() throws Exception {
        connected();
        RecordingCallback callback = new RecordingCallback();
        // the core answers while send() is still on the stack — the fastest response possible
        transport.onNextSend = () -> transport
                .deliver(MooMessage.complete("Success").requestId(0).jsonBody("{\"ok\":true}").build());

        rpc.sendRequest("com.roonlabs.registry:1", "info", null, callback);

        assertEquals(1, callback.responses.size());
        assertTrue(callback.responses.get(0).isComplete());
    }

    @Test
    public void continuesKeepTheExchangeOpenAndCompleteEndsIt() throws Exception {
        connected();
        RecordingCallback callback = new RecordingCallback();
        rpc.sendRequest("com.roonlabs.registry:1", "register", null, callback);

        transport.deliver(MooMessage.continuation("Registered").requestId(0).jsonBody("{\"n\":1}").build());
        transport.deliver(MooMessage.continuation("Registered").requestId(0).jsonBody("{\"n\":2}").build());
        transport.deliver(MooMessage.complete("Done").requestId(0).build());

        assertEquals(3, callback.responses.size());
        assertFalse(callback.responses.get(0).isComplete());
        assertTrue(callback.responses.get(2).isComplete());
        assertTrue(closeReasons.isEmpty());

        // the exchange is gone now; more traffic on its id is protocol confusion and fatal
        transport.deliver(MooMessage.continuation("Registered").requestId(0).build());
        assertEquals(1, closeReasons.size());
        assertTrue(transport.abortCalled);
    }

    @Test
    public void responseForUnknownRequestIdKillsTheConnection() {
        connected();
        transport.deliver(MooMessage.complete("Success").requestId(7).build());

        assertEquals(1, closeReasons.size());
        assertNotNull(closeReasons.get(0));
        assertTrue(transport.abortCalled);
        assertTrue(rpc.isClosed());
    }

    @Test
    public void undecodableFrameKillsTheConnection() {
        connected();
        transport.deliverRaw("not moo at all".getBytes(StandardCharsets.UTF_8));

        assertEquals(1, closeReasons.size());
        assertTrue(transport.abortCalled);
    }

    @Test
    public void incomingRequestIsDispatchedAndTheReplyEchoesTheCoreId() throws Exception {
        connected();
        AtomicReference<@Nullable MooIncomingRequest> seen = new AtomicReference<>();
        rpc.registerService("com.roonlabs.ping:1", request -> {
            seen.set(request);
            request.sendComplete("Success", null);
        });

        transport.deliver(
                MooMessage.request("com.roonlabs.ping:1", "ping").requestId(41).header("Logging", "quiet").build());

        MooIncomingRequest request = seen.get();
        assertNotNull(request);
        assertEquals("ping", request.getName());
        // the reply must be byte-identical to the shape the live core accepted for ten sustained minutes
        assertArrayEquals("MOO/1 COMPLETE Success\nRequest-Id: 41\n\n".getBytes(StandardCharsets.UTF_8),
                transport.sentFrames.get(0));
    }

    @Test
    public void requestForUnknownServiceIsAnsweredWithInvalidRequest() throws Exception {
        connected();
        transport.deliver(MooMessage.request("com.roonlabs.settings:1", "get").requestId(3).build());

        MooMessage reply = transport.sent(0);
        assertEquals(MooVerb.COMPLETE, reply.getVerb());
        assertEquals("InvalidRequest", reply.getName());
        assertEquals(3, reply.getRequestId());
        JsonObject body = JsonParser.parseString(String.valueOf(reply.bodyAsUtf8())).getAsJsonObject();
        assertEquals("unknown service: com.roonlabs.settings:1", body.get("error").getAsString());
        // an unknown service is answered, not treated as fatal
        assertTrue(closeReasons.isEmpty());
    }

    @Test
    public void closeFailsPendingExchangesExactlyOnce() throws Exception {
        connected();
        RecordingCallback callback = new RecordingCallback();
        rpc.sendRequest("com.roonlabs.registry:1", "register", null, callback);

        rpc.close();
        // the transport reporting its own close afterwards must not double anything
        transport.deliverClosed("remote closed");

        assertEquals(1, callback.lostCount.get());
        assertEquals(0, callback.responses.size());
        assertEquals(1, closeReasons.size());
        assertTrue(transport.closeCalled);
        assertThrows(IOException.class,
                () -> rpc.sendRequest("com.roonlabs.registry:1", "info", null, new RecordingCallback()));
    }

    @Test
    public void remoteCloseFailsPendingExchanges() throws Exception {
        connected();
        RecordingCallback callback = new RecordingCallback();
        rpc.sendRequest("com.roonlabs.registry:1", "register", null, callback);

        transport.deliverClosed("connection reset");

        assertEquals(1, callback.lostCount.get());
        assertEquals(List.of("connection reset"), closeReasons);
    }

    @Test
    public void sendFailureUnregistersTheCallbackAndThrows() {
        connected();
        transport.failSends = true;
        RecordingCallback callback = new RecordingCallback();

        assertThrows(IOException.class, () -> rpc.sendRequest("com.roonlabs.registry:1", "info", null, callback));

        // the entry is gone: a (hypothetical) response for that id is unknown and would be fatal — but the
        // callback itself must never fire
        assertEquals(0, callback.responses.size());
        assertEquals(0, callback.lostCount.get());
    }

    @Test
    public void throwingServiceHandlerDoesNotKillTheConnection() throws Exception {
        connected();
        rpc.registerService("com.roonlabs.ping:1", request -> {
            throw new IllegalStateException("handler bug (test)");
        });

        transport.deliver(MooMessage.request("com.roonlabs.ping:1", "ping").requestId(1).build());
        assertTrue(closeReasons.isEmpty());
        assertFalse(rpc.isClosed());

        // and a later, healthy exchange still works
        RecordingCallback callback = new RecordingCallback();
        rpc.sendRequest("com.roonlabs.registry:1", "info", null, callback);
        transport.deliver(MooMessage.complete("Success").requestId(0).build());
        assertEquals(1, callback.responses.size());
    }

    @Test
    public void throwingResponseCallbackKillsTheConnection() throws Exception {
        connected();
        rpc.sendRequest("com.roonlabs.registry:1", "info", null, new MooRpcCallback() {
            @Override
            public void onResponse(MooRpcResponse response) {
                throw new IllegalStateException("callback bug (test)");
            }

            @Override
            public void onConnectionLost() {
            }
        });

        transport.deliver(MooMessage.complete("Success").requestId(0).build());
        assertEquals(1, closeReasons.size());
        assertTrue(transport.abortCalled);
    }

    @Test
    public void lastReceivedFollowsTheInjectedClock() {
        connected();
        assertEquals(1_000_000L, rpc.getLastReceivedNanos());
        clock.set(5_000_000L);
        // even junk traffic proves the peer is alive before it proves anything else
        transport.deliverRaw(new byte[] { 1, 2, 3 });
        assertEquals(5_000_000L, rpc.getLastReceivedNanos());
    }

    @Test
    public void bodylessAndJsonAndMalformedBodiesSurfaceCorrectly() throws Exception {
        connected();
        AtomicReference<@Nullable MooRpcResponse> last = new AtomicReference<>();
        AtomicBoolean lost = new AtomicBoolean();
        MooRpcCallback callback = new MooRpcCallback() {
            @Override
            public void onResponse(MooRpcResponse response) {
                last.set(response);
            }

            @Override
            public void onConnectionLost() {
                lost.set(true);
            }
        };
        rpc.sendRequest("com.roonlabs.registry:1", "a", null, callback);
        rpc.sendRequest("com.roonlabs.registry:1", "b", null, callback);
        rpc.sendRequest("com.roonlabs.registry:1", "c", null, callback);

        // bodyless — the live core's error responses have this shape
        transport.deliver(MooMessage.complete("Unauthorized").requestId(0).build());
        MooRpcResponse bodyless = last.get();
        assertNotNull(bodyless);
        assertNull(bodyless.jsonBody());
        assertEquals("Unauthorized", bodyless.getName());
        assertFalse(bodyless.isSuccess());

        // json body
        transport.deliver(MooMessage.complete("Success").requestId(1).jsonBody("{\"x\":2}").build());
        MooRpcResponse json = last.get();
        assertNotNull(json);
        JsonObject body = json.jsonBody();
        assertNotNull(body);
        assertEquals(2, body.get("x").getAsInt());

        // malformed json body — surfaced to the consumer, whose move it is
        transport.deliver(MooMessage.complete("Success").requestId(2).jsonBody("{oops").build());
        MooRpcResponse malformed = last.get();
        assertNotNull(malformed);
        assertThrows(MooRpcException.class, malformed::jsonBody);
        assertFalse(lost.get());
    }

    @Test
    public void duplicateServiceRegistrationIsRejected() {
        connected();
        rpc.registerService("com.roonlabs.ping:1", request -> {
        });
        assertThrows(IllegalStateException.class, () -> rpc.registerService("com.roonlabs.ping:1", request -> {
        }));
    }
}
