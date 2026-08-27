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
import org.eclipse.jdt.annotation.Nullable;

/**
 * Receiving side of a {@link MooTransport}. Implementations must expect calls from transport threads.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface MooTransportListener {

    /**
     * Called for every received binary message; each one is expected to be one complete MOO frame.
     *
     * @param frame the frame bytes; ownership passes to the listener
     */
    void onFrame(byte[] frame);

    /**
     * Called exactly once when the transport is down, whatever the cause — remote close, local {@code close()}
     * or {@code abort()}, or an error. No {@link #onFrame} calls follow.
     *
     * @param reason a short human-readable cause, or {@code null} if none is known
     */
    void onClosed(@Nullable String reason);
}
