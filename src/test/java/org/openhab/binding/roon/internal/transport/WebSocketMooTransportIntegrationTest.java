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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openhab.binding.roon.internal.transport.TinyWebSocketServer.OP_BINARY;
import static org.openhab.binding.roon.internal.transport.TinyWebSocketServer.OP_CLOSE;
import static org.openhab.binding.roon.internal.transport.TinyWebSocketServer.OP_CONTINUATION;
import static org.openhab.binding.roon.internal.transport.TinyWebSocketServer.OP_PING;
import static org.openhab.binding.roon.internal.transport.TinyWebSocketServer.OP_PONG;
import static org.openhab.binding.roon.internal.transport.TinyWebSocketServer.OP_TEXT;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransport;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportListener;
import org.openhab.binding.roon.internal.transport.TinyWebSocketServer.Frame;

/**
 * End-to-end tests of {@link WebSocketMooTransport} and {@link WebSocketMooTransportConnector}: the real JDK
 * client against {@link TinyWebSocketServer} over the loopback interface.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
@Timeout(30)
public class WebSocketMooTransportIntegrationTest {

    private final HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    private final BlockingQueue<byte[]> frames = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> closeReasons = new LinkedBlockingQueue<>();

    private final MooTransportListener listener = new MooTransportListener() {
        @Override
        public void onFrame(byte[] frame) {
            frames.add(frame);
        }

        @Override
        public void onClosed(@Nullable String reason) {
            closeReasons.add(String.valueOf(reason));
        }
    };

    private @Nullable TinyWebSocketServer server;
    private @Nullable MooTransport transport;

    @BeforeEach
    public void startServer() throws IOException {
        server = new TinyWebSocketServer();
    }

    @AfterEach
    public void stopEverything() throws IOException {
        MooTransport transport = this.transport;
        if (transport != null) {
            transport.abort();
        }
        server().close();
    }

    private TinyWebSocketServer server() {
        TinyWebSocketServer server = this.server;
        if (server == null) {
            throw new IllegalStateException("no server");
        }
        return server;
    }

    private CompletableFuture<MooTransport> startConnecting(long timeoutMillis) {
        WebSocketMooTransportConnector connector = new WebSocketMooTransportConnector(client, timeoutMillis);
        int port = server().port();
        return CompletableFuture.supplyAsync(() -> {
            try {
                return connector.connect("127.0.0.1", port, listener);
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        });
    }

    private MooTransport connect() throws Exception {
        CompletableFuture<MooTransport> connecting = startConnecting(5000);
        server().accept();
        MooTransport transport = connecting.get(5, TimeUnit.SECONDS);
        this.transport = transport;
        return transport;
    }

    private byte[] nextFrame() throws InterruptedException {
        byte[] frame = frames.poll(5, TimeUnit.SECONDS);
        if (frame == null) {
            throw new AssertionError("no frame arrived");
        }
        return frame;
    }

    private String nextCloseReason() throws InterruptedException {
        String reason = closeReasons.poll(5, TimeUnit.SECONDS);
        if (reason == null) {
            throw new AssertionError("no close notification arrived");
        }
        return reason;
    }

    @Test
    public void aFrameTravelsBothWays() throws Exception {
        MooTransport transport = connect();

        transport.send(new byte[] { 1, 2, 3 });
        Frame sent = server().readFrame();
        assertEquals(OP_BINARY, sent.opcode());
        assertTrue(sent.fin());
        assertArrayEquals(new byte[] { 1, 2, 3 }, sent.payload());

        server().sendFrame(OP_BINARY, true, new byte[] { 7, 8 });
        assertArrayEquals(new byte[] { 7, 8 }, nextFrame());
    }

    @Test
    public void manyMessagesArriveInOrder() throws Exception {
        connect();
        for (int i = 0; i < 200; i++) {
            server().sendFrame(OP_BINARY, true, new byte[] { (byte) i, (byte) (i >> 8) });
        }
        for (int i = 0; i < 200; i++) {
            assertArrayEquals(new byte[] { (byte) i, (byte) (i >> 8) }, nextFrame());
        }
    }

    @Test
    public void aMessageSentInPartsArrivesAsOneFrame() throws Exception {
        connect();
        server().sendFrame(OP_BINARY, false, new byte[] { 1, 2 });
        server().sendFrame(OP_CONTINUATION, false, new byte[] { 3 });
        server().sendFrame(OP_CONTINUATION, true, new byte[] { 4, 5 });

        assertArrayEquals(new byte[] { 1, 2, 3, 4, 5 }, nextFrame());
        assertNull(frames.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    public void aLargeMessageArrivesIntact() throws Exception {
        connect();
        byte[] image = new byte[3 * 1024 * 1024];
        new Random(42).nextBytes(image);
        server().sendFrame(OP_BINARY, true, image);

        assertArrayEquals(image, nextFrame());
    }

    @Test
    public void aMessageOverTheCapEndsTheConnection() throws Exception {
        connect();
        byte[] tooBig = new byte[WebSocketMooTransport.MAX_FRAME_BYTES + 1];
        // the write fails part way once the client drops the connection; that is expected
        CompletableFuture.runAsync(() -> {
            try {
                server().sendFrame(OP_BINARY, true, tooBig);
            } catch (IOException e) {
                // the client hung up mid-write
            }
        });

        assertEquals("peer sent a message larger than " + WebSocketMooTransport.MAX_FRAME_BYTES + " bytes",
                nextCloseReason());
        assertNull(frames.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    public void aServerPingIsAnsweredWithAPong() throws Exception {
        connect();
        server().sendFrame(OP_PING, true, new byte[] { 9 });

        Frame pong = server().readFrame();
        assertEquals(OP_PONG, pong.opcode());
        assertArrayEquals(new byte[] { 9 }, pong.payload());
        assertTrue(closeReasons.isEmpty());
    }

    @Test
    public void theKeepaliveGoesOutAsAPing() throws Exception {
        MooTransport transport = connect();
        transport.sendPing();

        Frame ping = server().readFrame();
        assertEquals(OP_PING, ping.opcode());
        assertArrayEquals(new byte[] { 'R' }, ping.payload());
    }

    @Test
    public void aServerCloseIsReportedOnceAndAnswered() throws Exception {
        connect();
        server().sendClose(1000, "bye");

        assertEquals("bye", nextCloseReason());
        assertEquals(OP_CLOSE, server().readFrame().opcode());
        assertTrue(server().awaitEndOfStream(3000), "the connection is expected to end after the handshake");
        assertNull(closeReasons.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    public void closeSendsACloseFrameAndEndsWhenThePeerAnswers() throws Exception {
        MooTransport transport = connect();
        transport.close();

        assertEquals("closed locally", nextCloseReason());
        Frame close = server().readFrame();
        assertEquals(OP_CLOSE, close.opcode());
        assertEquals(1000, ((close.payload()[0] & 0xFF) << 8) | (close.payload()[1] & 0xFF));
        assertEquals("done", new String(close.payload(), 2, close.payload().length - 2, StandardCharsets.UTF_8));

        server().sendClose(1000, "");
        assertTrue(server().awaitEndOfStream(3000), "the connection is expected to end after the handshake");
        assertNull(closeReasons.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    public void aPeerThatNeverAnswersTheCloseIsDroppedAfterTheGrace() throws Exception {
        MooTransport transport = connect();
        transport.close();
        assertEquals(OP_CLOSE, server().readFrame().opcode());

        // no answer from the server: the transport drops the connection by itself
        assertTrue(server().awaitEndOfStream(10_000), "the connection is expected to be dropped");
    }

    @Test
    public void abortEndsTheConnectionAtOnce() throws Exception {
        MooTransport transport = connect();
        transport.abort();

        assertEquals("aborted locally", nextCloseReason());
        assertTrue(server().awaitEndOfStream(2000), "the connection is expected to end at once");
    }

    @Test
    public void textFromThePeerEndsTheConnection() throws Exception {
        connect();
        server().sendFrame(OP_TEXT, true, "hello".getBytes(StandardCharsets.UTF_8));

        assertEquals("peer sent a text frame", nextCloseReason());
        assertTrue(server().awaitEndOfStream(2000), "the connection is expected to end at once");
    }

    @Test
    public void aDroppedConnectionIsReported() throws Exception {
        connect();
        server().close();

        nextCloseReason(); // whatever the JDK calls it, exactly one notification
        assertNull(closeReasons.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    public void aHandshakeThatNeverCompletesTimesOutWithoutLeakingTheConnection() throws Exception {
        CompletableFuture<MooTransport> connecting = startConnecting(500);
        server().acceptConnection(); // TCP accepted, the opening handshake left unanswered

        ExecutionException e = assertThrows(ExecutionException.class, () -> connecting.get(5, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, e.getCause());

        // a late answer must not bring the abandoned connection to life
        try {
            server().completeHandshake();
        } catch (IOException ignored) {
            // the client already hung up
        }
        assertTrue(server().awaitEndOfStream(3000), "the abandoned connection is expected to be closed");
    }

    @Test
    public void aRefusedConnectionFailsFast() throws Exception {
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            closedPort = probe.getLocalPort();
        }
        WebSocketMooTransportConnector connector = new WebSocketMooTransportConnector(client, 5000);
        long start = System.nanoTime();

        assertThrows(IOException.class, () -> connector.connect("127.0.0.1", closedPort, listener));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(4), "a refusal must not wait out the timeout");
    }

    @Test
    public void concurrentSendsAreNeitherLostNorInterleaved() throws Exception {
        MooTransport transport = connect();
        int threads = 8;
        int perThread = 50;
        List<CompletableFuture<Void>> senders = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int id = t;
            senders.add(CompletableFuture.runAsync(() -> {
                Random random = new Random(id);
                for (int seq = 0; seq < perThread; seq++) {
                    byte[] frame = new byte[3 + random.nextInt(4000)];
                    frame[0] = (byte) id;
                    frame[1] = (byte) seq;
                    for (int i = 2; i < frame.length; i++) {
                        frame[i] = (byte) (id * 31 + seq);
                    }
                    try {
                        transport.send(frame);
                    } catch (IOException e) {
                        throw new CompletionException(e);
                    }
                }
            }));
        }

        int[] nextSeq = new int[threads];
        for (int n = 0; n < threads * perThread; n++) {
            Frame frame = server().readFrame();
            assertEquals(OP_BINARY, frame.opcode());
            byte[] payload = frame.payload();
            int id = payload[0];
            assertEquals(nextSeq[id]++, payload[1], "frames of one sender must arrive in order");
            for (int i = 2; i < payload.length; i++) {
                assertEquals((byte) (id * 31 + payload[1]), payload[i], "frame bytes must not interleave");
            }
        }
        CompletableFuture.allOf(senders.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
        assertTrue(closeReasons.isEmpty());
    }
}
