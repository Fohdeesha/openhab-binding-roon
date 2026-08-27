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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
