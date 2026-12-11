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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Receives the responses of one exchange opened with {@link MooRpcConnection#sendRequest}.
 *
 * <p>
 * {@link #onResponse} fires for every {@code CONTINUE} and for the terminal {@code COMPLETE} — an exchange may
 * see any number of continues first, and some (like {@code register}) never complete at all. Exactly one of
 * "a {@code COMPLETE} arrived" or {@link #onConnectionLost()} ends the exchange. Callbacks run on the
 * connection's receive thread and must not block.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
@FunctionalInterface
public interface MooRpcCallback {

    /**
     * Called for each response on the exchange.
     *
     * @param response the response
     */
    void onResponse(MooRpcResponse response);

    /**
     * Called when the connection dies while the exchange is still open. The exchange is over; no further
     * callbacks follow. Does nothing unless overridden: most exchanges have nothing to clean up, as the
     * session's own end reports the lost connection.
     */
    default void onConnectionLost() {
    }
}
