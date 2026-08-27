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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.websocket.api.RemoteEndpoint;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.WebSocketException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportListener;

/**
 * Tests for {@link JettyMooTransport}'s framing and close semantics over a mocked Jetty session.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class JettyMooTransportTest {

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

    private final JettyMooTransport transport = new JettyMooTransport(listener);
    private final Session session = mock(Session.class);
    private final RemoteEndpoint remote = mock(RemoteEndpoint.class);

    private void connect() {
        when(session.isOpen()).thenReturn(true);
        when(session.getRemote()).thenReturn(remote);
        transport.onWebSocketConnect(session);
    }

    @Test
    public void binaryPayloadSliceReachesTheListenerExactly() {
        connect();
        byte[] padded = { 9, 9, 1, 2, 3, 9 };
        transport.onWebSocketBinary(padded, 2, 3);

        assertEquals(1, frames.size());
        assertArrayEquals(new byte[] { 1, 2, 3 }, frames.get(0));
    }

    @Test
    public void sendWritesTheFrameAsOneBinaryMessage() throws Exception {
        connect();
        byte[] frame = { 4, 5, 6 };
        transport.send(frame);

        ArgumentCaptor<ByteBuffer> captor = ArgumentCaptor.forClass(ByteBuffer.class);
        verify(remote).sendBytes(captor.capture());
        byte[] written = new byte[captor.getValue().remaining()];
        captor.getValue().get(written);
        assertArrayEquals(frame, written);
    }

    @Test
    public void sendingWithoutAnOpenSessionThrows() {
        assertThrows(IOException.class, () -> transport.send(new byte[] { 1 }));

        connect();
        when(session.isOpen()).thenReturn(false);
        assertThrows(IOException.class, () -> transport.send(new byte[] { 1 }));
        assertThrows(IOException.class, transport::sendPing);
    }

    @Test
    public void textFramesAreAProtocolViolationAndAbort() throws Exception {
        connect();
        transport.onWebSocketText("hello");

        verify(session).disconnect();
        assertEquals(List.of("peer sent a text frame"), closeReasons);

        // the close event Jetty fires afterwards must not produce a second notification
        transport.onWebSocketClose(1006, "abnormal");
        assertEquals(1, closeReasons.size());
    }

    @Test
    public void remoteCloseNotifiesOnceWithTheReason() {
        connect();
        transport.onWebSocketClose(1000, "bye");
        transport.onWebSocketClose(1000, "bye again");

        assertEquals(List.of("bye"), closeReasons);
    }

    @Test
    public void errorBeforeCloseBecomesTheReportedReason() {
        connect();
        transport.onWebSocketError(new IOException("broken pipe"));
        transport.onWebSocketClose(1006, "");

        assertEquals(List.of("broken pipe"), closeReasons);
    }

    @Test
    public void closeSendsTheCloseFrameButDoesNotWaitForThePeer() {
        connect();
        transport.close();

        verify(session).close(anyInt(), anyString());
        assertEquals(1, closeReasons.size());
    }

    @Test
    public void abortDisconnectsHard() throws Exception {
        connect();
        transport.abort();

        verify(session).disconnect();
        assertEquals(1, closeReasons.size());
    }

    @Test
    public void pingGoesOutAsAWebSocketPing() throws Exception {
        connect();
        transport.sendPing();
        verify(remote).sendPing(any(ByteBuffer.class));
        assertTrue(closeReasons.isEmpty());
    }

    @Test
    public void aRuntimeExceptionFromASendSurfacesAsAnIOException() throws Exception {
        // Jetty reports "session closed since the isOpen check" as an unchecked WebSocketException; every
        // caller's recovery path handles IOException, so the unchecked form must not escape past this class
        connect();
        doThrow(new WebSocketException("session closed (test)")).when(remote).sendBytes(any(ByteBuffer.class));
        doThrow(new WebSocketException("session closed (test)")).when(remote).sendPing(any(ByteBuffer.class));

        assertThrows(IOException.class, () -> transport.send(new byte[] { 1 }));
        assertThrows(IOException.class, transport::sendPing);
    }

    @Test
    public void aRuntimeExceptionFetchingTheRemoteSurfacesAsAnIOException() {
        connect();
        when(session.getRemote()).thenThrow(new WebSocketException("session closed (test)"));

        assertThrows(IOException.class, () -> transport.send(new byte[] { 1 }));
    }

    @Test
    public void aSessionArrivingAfterAbortIsDisconnectedImmediately() throws Exception {
        // a connect can be given up on (e.g. a timeout) while the upgrade still completes in the background;
        // the late session must not stay open with nobody left to ever close it
        transport.abort();
        connect();

        verify(session).disconnect();
    }

    @Test
    public void aSessionArrivingAfterCloseIsDisconnectedImmediately() throws Exception {
        transport.close();
        connect();

        verify(session).disconnect();
    }
}
