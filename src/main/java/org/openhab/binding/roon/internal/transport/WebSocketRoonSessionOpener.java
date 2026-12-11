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
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.RoonBindingConstants;
import org.openhab.binding.roon.internal.session.RoonCoreSession;
import org.openhab.binding.roon.internal.session.RoonSession;
import org.openhab.binding.roon.internal.session.RoonSessionListener;
import org.openhab.binding.roon.internal.session.RoonSessionOpener;
import org.openhab.binding.roon.internal.session.RoonTokenSource;
import org.openhab.core.common.ThreadPoolManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The production {@link RoonSessionOpener}: the JDK's HTTP client dialing real cores over WebSocket.
 *
 * <p>
 * The JDK client, rather than the Jetty one openHAB provides, keeps the binding independent of the Jetty
 * generation an openHAB version ships, so one build runs on openHAB 4.3 and 5.x alike. The client is provisioned
 * lazily on first use and released again by {@link #dispose()}.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class WebSocketRoonSessionOpener implements RoonSessionOpener {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    private final Logger logger = LoggerFactory.getLogger(WebSocketRoonSessionOpener.class);

    private final String displayVersion;
    private final ScheduledExecutorService scheduler = ThreadPoolManager
            .getScheduledPool(RoonBindingConstants.BINDING_ID);

    private @Nullable HttpClient client; // guarded by this

    /**
     * Creates the opener.
     *
     * @param displayVersion the version string shown for this extension in Roon
     */
    public WebSocketRoonSessionOpener(String displayVersion) {
        this.displayVersion = displayVersion;
    }

    @Override
    public RoonSession open(String host, int port, @Nullable String expectedCoreId, RoonTokenSource tokenSource,
            RoonSessionListener listener) throws IOException {
        return RoonCoreSession.open(new WebSocketMooTransportConnector(provisionClient()), host, port, expectedCoreId,
                tokenSource, displayVersion, listener, scheduler);
    }

    @Override
    public void dispose() {
        HttpClient client;
        synchronized (this) {
            client = this.client;
            this.client = null;
        }
        // from Java 21 on, a client can be closed, which ends its threads at once; on Java 17 they end once the
        // dropped client is garbage-collected
        if (client instanceof AutoCloseable closeable) {
            // closing waits for the client's connections to end; keep that off the caller's (framework) thread
            scheduler.execute(() -> {
                try {
                    closeable.close();
                } catch (Exception e) {
                    logger.debug("Closing the WebSocket client failed: {}", e.getMessage());
                }
            });
        }
    }

    private synchronized HttpClient provisionClient() {
        HttpClient client = this.client;
        if (client == null) {
            // a core is always on the local network: never route it through a proxy configured for the JVM
            client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).proxy(HttpClient.Builder.NO_PROXY).build();
            this.client = client;
        }
        return client;
    }
}
