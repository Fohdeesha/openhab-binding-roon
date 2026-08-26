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
package org.openhab.binding.roon.internal.protocol.moo;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Thrown when a received frame cannot be decoded as a MOO message.
 *
 * <p>
 * A well-behaved Roon core only sends well-formed frames, but the wire format has shifted between Roon releases
 * before. Callers should treat this exception as fatal for the connection that produced the frame: once one frame
 * is unreadable there is no way to trust the rest of the stream, and dropping the connection (as the first-party
 * client does) is the safe reaction.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class MooDecodeException extends Exception {

    private static final long serialVersionUID = 1L;

    public MooDecodeException(String message) {
        super(message);
    }

    public MooDecodeException(String message, Throwable cause) {
        super(message, cause);
    }
}
