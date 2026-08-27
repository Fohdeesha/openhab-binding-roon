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
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.openhab.binding.roon.internal.RoonBindingConstants;
import org.openhab.binding.roon.internal.session.RoonCoreSession;
import org.openhab.binding.roon.internal.session.RoonSession;
import org.openhab.binding.roon.internal.session.RoonSessionListener;
import org.openhab.binding.roon.internal.session.RoonSessionOpener;
import org.openhab.binding.roon.internal.session.RoonTokenSource;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.io.net.http.WebSocketFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The production {@link RoonSessionOpener}: a dedicated Jetty WebSocket client dialing real cores.
 *
 * <p>
 * The client is deliberately not the framework's shared one. Roon's image service answers with whole images in
 * single MOO frames, far beyond the default 64 KiB binary-message cap, and a message-size policy is client-wide
 * in this Jetty generation — the shared client must not be reconfigured, so this binding runs its own. It is
 * provisioned lazily on first use and released again by {@link #dispose()}.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class JettyRoonSessionOpener implements RoonSessionOpener {

    /** Generous cap for a single MOO frame; sized for the image service's full-image bodies. */
    private static final int MAX_FRAME_BYTES = 16 * 1024 * 1024;
    private static final long CONNECT_TIMEOUT_MILLIS = 10_000;

    private final Logger logger = LoggerFactory.getLogger(JettyRoonSessionOpener.class);

    private final WebSocketFactory webSocketFactory;
    private final String displayVersion;
    private final ScheduledExecutorService scheduler = ThreadPoolManager
            .getScheduledPool(RoonBindingConstants.BINDING_ID);

    private @Nullable WebSocketClient client; // guarded by this

    /**
     * Creates the opener.
     *
     * @param webSocketFactory provisions the Jetty client
     * @param displayVersion the version string shown for this extension in Roon
     */
    public JettyRoonSessionOpener(WebSocketFactory webSocketFactory, String displayVersion) {
        this.webSocketFactory = webSocketFactory;
        this.displayVersion = displayVersion;
    }

    @Override
    public RoonSession open(String host, int port, @Nullable String expectedCoreId, RoonTokenSource tokenSource,
            RoonSessionListener listener) throws IOException {
        WebSocketClient client = provisionClient();
        return RoonCoreSession.open(new JettyMooTransportConnector(client), host, port, expectedCoreId, tokenSource,
                displayVersion, listener, scheduler);
    }

    @Override
    public void dispose() {
        WebSocketClient client;
        synchronized (this) {
            client = this.client;
            this.client = null;
        }
        if (client != null) {
            // stopping joins Jetty threads; keep that off the caller's (framework) thread
            WebSocketClient toStop = client;
            scheduler.execute(() -> {
                try {
                    toStop.stop();
                } catch (Exception e) {
                    logger.debug("Stopping the WebSocket client failed: {}", e.getMessage());
                }
            });
        }
    }

    private synchronized WebSocketClient provisionClient() throws IOException {
        WebSocketClient client = this.client;
        if (client != null) {
            return client;
        }
        client = webSocketFactory.createWebSocketClient(RoonBindingConstants.BINDING_ID);
        client.getPolicy().setMaxBinaryMessageSize(MAX_FRAME_BYTES);
        client.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
        try {
            client.start();
        } catch (Exception e) {
            throw new IOException("cannot start the WebSocket client: " + e.getMessage(), e);
        }
        this.client = client;
        return client;
    }
}
