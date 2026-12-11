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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportListener;

/**
 * Tests for {@link WebSocketMooTransport}'s framing, send and close semantics over a mocked JDK WebSocket.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class WebSocketMooTransportTest {

    private static final int CAP = 64;

    private final List<byte[]> frames = new ArrayList<>();
    private final List<@Nullable String> closeReasons = new ArrayList<>();

    private final MooTransportListener listener = new MooTransportListener() {
        @Override
        public void onFrame(byte[] frame) {
            frames.add(frame);
        }

        @Override
        public void onClosed(@Nullable String reason) {
            closeReasons.add(reason);
        }
    };

    private final WebSocketMooTransport transport = new WebSocketMooTransport(listener, CAP, 200, 50);
    private final WebSocket webSocket = mock(WebSocket.class);

    private void open() {
        CompletableFuture<WebSocket> done = CompletableFuture.completedFuture(webSocket);
        when(webSocket.sendBinary(any(ByteBuffer.class), anyBoolean())).thenReturn(done);
        when(webSocket.sendPing(any(ByteBuffer.class))).thenReturn(done);
        when(webSocket.sendClose(anyInt(), anyString())).thenReturn(done);
        transport.onOpen(webSocket);
    }

    private static ByteBuffer bytes(int... values) {
        byte[] array = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            array[i] = (byte) values[i];
        }
        return ByteBuffer.wrap(array);
    }

    @Test
    public void openingAsksForTheFirstMessage() {
        open();
        verify(webSocket).request(1);
    }

    @Test
    public void aWholeMessageReachesTheListenerExactlyAndTheNextIsRequested() {
        open();
        transport.onBinary(webSocket, bytes(1, 2, 3), true);

        assertEquals(1, frames.size());
        assertArrayEquals(new byte[] { 1, 2, 3 }, frames.get(0));
        verify(webSocket, times(2)).request(1);
    }

    @Test
    public void aMessageInPartsIsJoinedIntoOneFrame() {
        open();
        transport.onBinary(webSocket, bytes(1, 2), false);
        transport.onBinary(webSocket, bytes(3), false);
        assertTrue(frames.isEmpty());
        transport.onBinary(webSocket, bytes(4, 5), true);
        transport.onBinary(webSocket, bytes(6), true);

        assertEquals(2, frames.size());
        assertArrayEquals(new byte[] { 1, 2, 3, 4, 5 }, frames.get(0));
        assertArrayEquals(new byte[] { 6 }, frames.get(1));
    }

    @Test
    public void aMessageOfExactlyTheCapIsDelivered() {
        open();
        transport.onBinary(webSocket, ByteBuffer.wrap(new byte[CAP / 2]), false);
        transport.onBinary(webSocket, ByteBuffer.wrap(new byte[CAP / 2]), true);

        assertEquals(1, frames.size());
        assertEquals(CAP, frames.get(0).length);
        assertTrue(closeReasons.isEmpty());
    }

    @Test
    public void aMessageOverTheCapEndsTheConnection() {
        open();
        transport.onBinary(webSocket, ByteBuffer.wrap(new byte[CAP / 2]), false);
        transport.onBinary(webSocket, ByteBuffer.wrap(new byte[CAP / 2 + 1]), true);

        assertTrue(frames.isEmpty());
        verify(webSocket).abort();
        assertEquals(List.of("peer sent a message larger than " + CAP + " bytes"), closeReasons);
    }

    @Test
    public void textIsAProtocolViolationAndAborts() {
        open();
        transport.onText(webSocket, "hello", true);

        verify(webSocket).abort();
        assertEquals(List.of("peer sent a text frame"), closeReasons);

        // whatever the JDK reports afterwards must not produce a second notification
        transport.onClose(webSocket, 1006, "abnormal");
        transport.onError(webSocket, new IOException("closed"));
        assertEquals(1, closeReasons.size());
    }

    @Test
    public void remoteCloseNotifiesOnceWithTheReason() {
        open();
        transport.onClose(webSocket, 1000, "bye");
        transport.onClose(webSocket, 1000, "bye again");

        assertEquals(List.of("bye"), closeReasons);
    }

    @Test
    public void aRemoteCloseWithoutAReasonReportsItsCode() {
        open();
        transport.onClose(webSocket, 1001, "");

        assertEquals(List.of("websocket closed (1001)"), closeReasons);
    }

    @Test
    public void anErrorEndsTheTransportWithItsMessage() {
        open();
        transport.onError(webSocket, new IOException("broken pipe"));

        assertEquals(List.of("broken pipe"), closeReasons);
    }

    @Test
    public void anErrorWithoutAMessageIsNamedByItsType() {
        open();
        transport.onError(webSocket, new IOException());

        assertEquals(List.of("IOException"), closeReasons);
    }

    @Test
    public void sendWritesTheFrameAsOneWholeBinaryMessage() throws Exception {
        open();
        transport.send(new byte[] { 4, 5, 6 });

        ArgumentCaptor<ByteBuffer> captor = ArgumentCaptor.forClass(ByteBuffer.class);
        verify(webSocket).sendBinary(captor.capture(), eq(true));
        byte[] written = new byte[captor.getValue().remaining()];
        captor.getValue().get(written);
        assertArrayEquals(new byte[] { 4, 5, 6 }, written);
    }

    @Test
    public void pingGoesOutAsAWebSocketPing() throws Exception {
        open();
        transport.sendPing();

        verify(webSocket).sendPing(any(ByteBuffer.class));
        assertTrue(closeReasons.isEmpty());
    }

    @Test
    public void sendingWithoutAnOpenConnectionThrows() {
        assertThrows(IOException.class, () -> transport.send(new byte[] { 1 }));
        assertThrows(IOException.class, transport::sendPing);

        open();
        when(webSocket.isOutputClosed()).thenReturn(true);
        assertThrows(IOException.class, () -> transport.send(new byte[] { 1 }));
        assertThrows(IOException.class, transport::sendPing);
        verify(webSocket, never()).sendBinary(any(ByteBuffer.class), anyBoolean());
    }

    @Test
    public void aFailedSendSurfacesAsAnIOException() {
        open();
        when(webSocket.sendBinary(any(ByteBuffer.class), anyBoolean()))
                .thenReturn(CompletableFuture.failedFuture(new IOException("connection reset (test)")));
        when(webSocket.sendPing(any(ByteBuffer.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("Send pending")));

        IOException e = assertThrows(IOException.class, () -> transport.send(new byte[] { 1 }));
        assertEquals("websocket send failed: connection reset (test)", e.getMessage());
        assertThrows(IOException.class, transport::sendPing);
    }

    @Test
    public void aRuntimeExceptionFromASendSurfacesAsAnIOException() {
        // every caller's recovery path handles IOException, so the unchecked form must not escape this class
        open();
        when(webSocket.sendBinary(any(ByteBuffer.class), anyBoolean()))
                .thenThrow(new IllegalStateException("closed (test)"));

        assertThrows(IOException.class, () -> transport.send(new byte[] { 1 }));
    }

    @Test
    public void aSendThatNeverFinishesAbortsTheConnection() {
        open();
        when(webSocket.sendBinary(any(ByteBuffer.class), anyBoolean())).thenReturn(new CompletableFuture<>());

        IOException e = assertThrows(IOException.class, () -> transport.send(new byte[] { 1 }));
        assertEquals("websocket send timed out", e.getMessage());
        verify(webSocket).abort();
        assertEquals(List.of("websocket send timed out"), closeReasons);
    }

    @Test
    public void closeSendsTheCloseFrameNotifiesAtOnceAndDropsTheConnectionAfterTheGrace() {
        open();
        transport.close();

        verify(webSocket).sendClose(WebSocket.NORMAL_CLOSURE, "done");
        assertEquals(List.of("closed locally"), closeReasons);
        // a peer that never answers the close must not keep the connection open
        verify(webSocket, timeout(2000)).abort();
    }

    @Test
    public void abortDropsTheConnectionAtOnce() {
        open();
        transport.abort();
        transport.abort();

        verify(webSocket, times(2)).abort();
        assertEquals(List.of("aborted locally"), closeReasons);
    }

    @Test
    public void aConnectionArrivingAfterAbortIsDroppedAtOnce() {
        // a connect can be given up on (e.g. a timeout) while the handshake still completes in the background;
        // the late connection must not stay open with nobody left to ever close it
        transport.abort();
        transport.onOpen(webSocket);

        verify(webSocket).abort();
        verify(webSocket, never()).request(1);
    }

    @Test
    public void aConnectionArrivingAfterCloseIsDroppedAtOnce() {
        transport.close();
        transport.onOpen(webSocket);

        verify(webSocket).abort();
        verify(webSocket, never()).request(1);
    }

    @Test
    public void aConnectionHandedOverBeforeOnOpenCanSendAtOnce() throws Exception {
        // the connect call returns when the handshake completes, possibly before the JDK has run onOpen; the
        // session sends its first request right then
        when(webSocket.sendBinary(any(ByteBuffer.class), anyBoolean()))
                .thenReturn(CompletableFuture.completedFuture(webSocket));
        transport.opened(webSocket);
        transport.send(new byte[] { 7 });

        verify(webSocket).sendBinary(any(ByteBuffer.class), eq(true));
    }
}
