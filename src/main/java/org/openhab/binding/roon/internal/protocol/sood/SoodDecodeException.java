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
package org.openhab.binding.roon.internal.protocol.sood;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Thrown when a datagram cannot be decoded as a SOOD message.
 *
 * <p>
 * Unlike a MOO decode failure this is a routine event, not a fault: the SOOD port sees other extensions'
 * queries, our own looped-back multicast, and arbitrary junk. Discovery should catch this, drop the datagram
 * and keep listening.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class SoodDecodeException extends Exception {

    private static final long serialVersionUID = 1L;

    public SoodDecodeException(String message) {
        super(message);
    }
}
