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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransport;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportListener;

/**
 * Tests for {@link WebSocketMooTransportConnector}'s paths over a mocked JDK client. The real handshake is
 * covered by {@link WebSocketMooTransportIntegrationTest}.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class WebSocketMooTransportConnectorTest {

    private final HttpClient client = mock(HttpClient.class);
    private final WebSocket.Builder builder = mock(WebSocket.Builder.class);

    private final MooTransportListener listener = new MooTransportListener() {
        @Override
        public void onFrame(byte[] frame) {
        }

        @Override
        public void onClosed(@Nullable String reason) {
        }
    };

    @BeforeEach
    public void wireTheBuilder() {
        when(client.newWebSocketBuilder()).thenReturn(builder);
        when(builder.connectTimeout(any(Duration.class))).thenReturn(builder);
    }

    private WebSocket.Listener capturedListener() {
        ArgumentCaptor<WebSocket.Listener> captor = ArgumentCaptor.forClass(WebSocket.Listener.class);
        verify(builder).buildAsync(any(URI.class), captor.capture());
        return captor.getValue();
    }

    @Test
    public void aConnectTimeoutCancelsAndTerminatesTheTransport() {
        // the handshake never completes within the wait, and then completes anyway after the connector has
        // already given up; the late connection must be dropped instead of leaking
        CompletableFuture<WebSocket> neverCompleting = new CompletableFuture<>();
        when(builder.buildAsync(any(URI.class), any(WebSocket.Listener.class))).thenReturn(neverCompleting);
        WebSocketMooTransportConnector connector = new WebSocketMooTransportConnector(client, 50);

        assertThrows(IOException.class, () -> connector.connect("192.168.1.25", 9330, listener));
        assertTrue(neverCompleting.isCancelled(), "the pending handshake is expected to have been cancelled");

        WebSocket late = mock(WebSocket.class);
        capturedListener().onOpen(late);
        verify(late).abort();
    }

    @Test
    public void theHandshakeWaitIsTheConnectTimeout() throws Exception {
        when(builder.buildAsync(any(URI.class), any(WebSocket.Listener.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(WebSocket.class)));
        new WebSocketMooTransportConnector(client, 1234).connect("192.168.1.25", 9330, listener);

        verify(builder).connectTimeout(Duration.ofMillis(1234));
    }

    @Test
    public void theEndpointUriCarriesNamesAndAddressesOfEveryKind() throws Exception {
        when(builder.buildAsync(any(URI.class), any(WebSocket.Listener.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(WebSocket.class)));
        WebSocketMooTransportConnector connector = new WebSocketMooTransportConnector(client, 5000);

        connector.connect("192.168.1.25", 9330, listener);
        connector.connect("roon-core.lan", 9331, listener);
        connector.connect("2001:db8::5", 9330, listener); // an IPv6 literal needs brackets in a URI

        ArgumentCaptor<URI> uri = ArgumentCaptor.forClass(URI.class);
        verify(builder, times(3)).buildAsync(uri.capture(), any(WebSocket.Listener.class));
        assertEquals(
                List.of("ws://192.168.1.25:9330/api", "ws://roon-core.lan:9331/api", "ws://[2001:db8::5]:9330/api"),
                uri.getAllValues().stream().map(URI::toString).toList());
    }

    @Test
    public void aHostNoUriCanCarryIsAnIOExceptionAndNothingIsDialed() {
        WebSocketMooTransportConnector connector = new WebSocketMooTransportConnector(client, 50);

        // a port typed into the host field, and a name with a character host names may not contain
        assertThrows(IOException.class, () -> connector.connect("192.168.1.5:9330", 9330, listener));
        assertThrows(IOException.class, () -> connector.connect("roon_core", 9330, listener));
        verify(client, never()).newWebSocketBuilder();
    }

    @Test
    public void aFailedHandshakeIsAnIOExceptionAndTerminatesTheTransport() {
        when(builder.buildAsync(any(URI.class), any(WebSocket.Listener.class)))
                .thenReturn(CompletableFuture.failedFuture(new ConnectException("Connection refused")));
        WebSocketMooTransportConnector connector = new WebSocketMooTransportConnector(client, 50);

        IOException e = assertThrows(IOException.class, () -> connector.connect("192.168.1.25", 9330, listener));
        assertEquals("connecting to ws://192.168.1.25:9330/api failed: Connection refused", e.getMessage());

        WebSocket late = mock(WebSocket.class);
        capturedListener().onOpen(late);
        verify(late).abort();
    }

    @Test
    public void aBuilderThatRefusesTheRequestIsAnIOException() {
        when(builder.buildAsync(any(URI.class), any(WebSocket.Listener.class)))
                .thenThrow(new IllegalArgumentException("bad uri (test)"));

        assertThrows(IOException.class,
                () -> new WebSocketMooTransportConnector(client, 50).connect("192.168.1.25", 9330, listener));
    }

    @Test
    public void theTransportCanSendAsSoonAsConnectReturns() throws Exception {
        // the handshake future completes before the JDK has necessarily run onOpen; the session's first request
        // goes out right after connect returns
        WebSocket webSocket = mock(WebSocket.class);
        when(webSocket.sendBinary(any(ByteBuffer.class), anyBoolean()))
                .thenReturn(CompletableFuture.completedFuture(webSocket));
        when(builder.buildAsync(any(URI.class), any(WebSocket.Listener.class)))
                .thenReturn(CompletableFuture.completedFuture(webSocket));

        MooTransport transport = new WebSocketMooTransportConnector(client, 5000).connect("192.168.1.25", 9330,
                listener);
        transport.send(new byte[] { 1 });

        verify(webSocket).sendBinary(any(ByteBuffer.class), anyBoolean());
    }
}
