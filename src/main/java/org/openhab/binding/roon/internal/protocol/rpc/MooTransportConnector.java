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
package org.openhab.binding.roon.internal.protocol.rpc;

import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Opens {@link MooTransport}s to a Roon core. The production implementation dials a WebSocket; tests substitute
 * an in-memory pipe.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface MooTransportConnector {

    /**
     * Connects to a core's MOO endpoint and returns the open transport. The listener may start receiving events
     * before this method returns.
     *
     * @param host host name or IP address of the core
     * @param port port of the core's HTTP API (the WebSocket endpoint lives on the same port)
     * @param listener receives frames and the close event
     * @return the connected transport
     * @throws IOException if the connection cannot be established
     */
    MooTransport connect(String host, int port, MooTransportListener listener) throws IOException;
}
