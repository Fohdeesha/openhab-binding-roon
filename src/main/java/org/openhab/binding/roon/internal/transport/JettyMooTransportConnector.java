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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransport;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportConnector;
import org.openhab.binding.roon.internal.protocol.rpc.MooTransportListener;

/**
 * Dials a core's WebSocket API endpoint, {@code ws://<host>:<port>/api}, with a bounded connect wait.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class JettyMooTransportConnector implements MooTransportConnector {

    private static final long CONNECT_TIMEOUT_SECONDS = 10;

    private final WebSocketClient client;
    private final long connectTimeoutSeconds;

    /**
     * Creates the connector.
     *
     * @param client the started Jetty client to dial with
     */
    public JettyMooTransportConnector(WebSocketClient client) {
        this(client, CONNECT_TIMEOUT_SECONDS);
    }

    // package-private so tests can shrink the wait
    JettyMooTransportConnector(WebSocketClient client, long connectTimeoutSeconds) {
        this.client = client;
        this.connectTimeoutSeconds = connectTimeoutSeconds;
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
        JettyMooTransport transport = new JettyMooTransport(listener);
        Future<Session> future;
        try {
            future = client.connect(transport, uri);
        } catch (RuntimeException e) {
            throw new IOException("cannot start connecting to " + uri + ": " + e.getMessage(), e);
        }
        try {
            future.get(connectTimeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            // the abort terminates the transport, so a session that still completes the upgrade after the
            // cancel is disconnected on arrival instead of sitting open with no owner
            future.cancel(true);
            transport.abort();
            throw new IOException("connecting to " + uri + " timed out");
        } catch (ExecutionException e) {
            transport.abort();
            Throwable cause = e.getCause();
            throw new IOException(
                    "connecting to " + uri + " failed: " + (cause == null ? e.getMessage() : cause.getMessage()),
                    cause == null ? e : cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            transport.abort();
            throw new IOException("connecting to " + uri + " was interrupted");
        }
        return transport;
    }
}
