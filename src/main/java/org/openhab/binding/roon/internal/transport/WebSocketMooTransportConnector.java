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

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransport;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportConnector;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportListener;

/**
 * Dials a core's WebSocket API endpoint, {@code ws://<host>:<port>/api}, with a bounded connect wait.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class WebSocketMooTransportConnector implements MooTransportConnector {

    private static final long CONNECT_TIMEOUT_MILLIS = 10_000;

    private final HttpClient client;
    private final long connectTimeoutMillis;

    /**
     * Creates the connector.
     *
     * @param client the client to dial with
     */
    public WebSocketMooTransportConnector(HttpClient client) {
        this(client, CONNECT_TIMEOUT_MILLIS);
    }

    // package-private so tests can shrink the wait
    WebSocketMooTransportConnector(HttpClient client, long connectTimeoutMillis) {
        this.client = client;
        this.connectTimeoutMillis = connectTimeoutMillis;
    }

    @Override
    public MooTransport connect(String host, int port, MooTransportListener listener) throws IOException {
        URI uri;
        try {
            // this constructor brackets an IPv6 literal, and refuses what no URI can carry as a host name
            uri = new URI("ws", null, host, port, "/api", null, null);
        } catch (URISyntaxException e) {
            throw new IOException("not a usable host: " + e.getMessage(), e);
        }
        WebSocketMooTransport transport = new WebSocketMooTransport(listener);
        CompletableFuture<WebSocket> opening;
        try {
            opening = client.newWebSocketBuilder().connectTimeout(Duration.ofMillis(connectTimeoutMillis))
                    .buildAsync(uri, transport);
        } catch (RuntimeException e) {
            throw new IOException("cannot start connecting to " + uri + ": " + e.getMessage(), e);
        }
        WebSocket webSocket;
        try {
            webSocket = opening.get(connectTimeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // the abort terminates the transport, so a connection that still completes its handshake after the
            // cancel is dropped on arrival instead of sitting open with no owner
            opening.cancel(true);
            transport.abort();
            throw new IOException("connecting to " + uri + " timed out");
        } catch (ExecutionException e) {
            transport.abort();
            Throwable cause = WebSocketMooTransport.causeOf(e);
            throw new IOException("connecting to " + uri + " failed: " + WebSocketMooTransport.describe(cause), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            opening.cancel(true);
            transport.abort();
            throw new IOException("connecting to " + uri + " was interrupted");
        }
        transport.opened(webSocket);
        return transport;
    }
}
