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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.CompletableFuture;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportListener;

/**
 * Tests for {@link JettyMooTransportConnector}'s failure paths over a mocked Jetty client. The success path
 * needs a live WebSocket peer and is covered by the live validation instead.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class JettyMooTransportConnectorTest {

    private final WebSocketClient client = mock(WebSocketClient.class);

    private final MooTransportListener listener = new MooTransportListener() {
        @Override
        public void onFrame(byte[] frame) {
        }

        @Override
        public void onClosed(@Nullable String reason) {
        }
    };

    @Test
    public void aConnectTimeoutCancelsAndTerminatesTheTransport() throws Exception {
        // the upgrade never completes within the wait — and then completes anyway, after the connector has
        // already given up; the late session must be disconnected instead of leaking an open connection
        CompletableFuture<Session> neverCompleting = new CompletableFuture<>();
        when(client.connect(any(), any(URI.class))).thenReturn(neverCompleting);
        JettyMooTransportConnector connector = new JettyMooTransportConnector(client, 0);

        assertThrows(IOException.class, () -> connector.connect("192.168.1.25", 9330, listener));
        assertTrue(neverCompleting.isCancelled(), "the pending upgrade is expected to have been cancelled");

        ArgumentCaptor<Object> endpointCaptor = ArgumentCaptor.forClass(Object.class);
        verify(client).connect(endpointCaptor.capture(), any(URI.class));
        JettyMooTransport transport = (JettyMooTransport) endpointCaptor.getValue();
        Session lateSession = mock(Session.class);
        transport.onWebSocketConnect(lateSession);
        verify(lateSession).disconnect();
    }

    @Test
    public void theEndpointUriCarriesNamesAndAddressesOfEveryKind() throws Exception {
        when(client.connect(any(), any(URI.class))).thenReturn(CompletableFuture.completedFuture(mock(Session.class)));
        JettyMooTransportConnector connector = new JettyMooTransportConnector(client, 5);
        ArgumentCaptor<URI> uri = ArgumentCaptor.forClass(URI.class);

        connector.connect("192.168.1.25", 9330, listener);
        connector.connect("roon-core.lan", 9331, listener);
        connector.connect("2001:db8::5", 9330, listener); // an IPv6 literal needs brackets in a URI

        verify(client, org.mockito.Mockito.times(3)).connect(any(), uri.capture());
        assertEquals(java.util.List.of("ws://192.168.1.25:9330/api", "ws://roon-core.lan:9331/api",
                "ws://[2001:db8::5]:9330/api"), uri.getAllValues().stream().map(URI::toString).toList());
    }

    @Test
    public void aHostNoUriCanCarryIsAnIOExceptionAndNothingIsDialed() throws Exception {
        JettyMooTransportConnector connector = new JettyMooTransportConnector(client, 0);

        // a port typed into the host field, and a name with a character host names may not contain
        assertThrows(IOException.class, () -> connector.connect("192.168.1.5:9330", 9330, listener));
        assertThrows(IOException.class, () -> connector.connect("roon_core", 9330, listener));
        verify(client, never()).connect(any(), any(URI.class));
    }

    @Test
    public void aFailedUpgradeTerminatesTheTransport() throws Exception {
        CompletableFuture<Session> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IOException("connection refused (test)"));
        when(client.connect(any(), any(URI.class))).thenReturn(failed);
        JettyMooTransportConnector connector = new JettyMooTransportConnector(client, 0);

        assertThrows(IOException.class, () -> connector.connect("192.168.1.25", 9330, listener));

        ArgumentCaptor<Object> endpointCaptor = ArgumentCaptor.forClass(Object.class);
        verify(client).connect(endpointCaptor.capture(), any(URI.class));
        JettyMooTransport transport = (JettyMooTransport) endpointCaptor.getValue();
        Session lateSession = mock(Session.class);
        transport.onWebSocketConnect(lateSession);
        verify(lateSession).disconnect();
    }
}
