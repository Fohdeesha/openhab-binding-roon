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
 * One open, bidirectional frame pipe to a Roon core — in production a WebSocket connection.
 *
 * <p>
 * A transport is created already connected, with the receiving side wired to a {@link MooTransportListener}.
 * Implementations must be safe to call from any thread and must tolerate {@link #close()} and {@link #abort()}
 * at any time, including repeatedly.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface MooTransport {

    /**
     * Sends one complete MOO frame as a single binary message.
     *
     * @param frame the frame bytes
     * @throws IOException if the transport cannot (or can no longer) send
     */
    void send(byte[] frame) throws IOException;

    /**
     * Sends a transport-level keepalive (a WebSocket ping). Purely advisory: implementations without such a
     * concept may do nothing.
     *
     * @throws IOException if the transport cannot (or can no longer) send
     */
    void sendPing() throws IOException;

    /**
     * Closes the transport politely (WebSocket close handshake). The listener's
     * {@link MooTransportListener#onClosed} fires when the transport is down — implementations must fire it even
     * if the peer never answers the handshake.
     */
    void close();

    /**
     * Tears the transport down immediately, without a handshake. This is the right call for a peer that has
     * stopped responding: a poisoned Roon core keeps the socket open but answers nothing, not even a close
     * handshake, so a polite close would linger.
     */
    void abort();
}
