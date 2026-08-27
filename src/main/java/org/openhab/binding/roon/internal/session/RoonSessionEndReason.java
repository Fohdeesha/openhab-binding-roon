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
package org.openhab.binding.roon.internal.session;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Why a {@link RoonCoreSession} ended. The reasons are separated by what the reconnect policy does next, not by
 * transport detail.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public enum RoonSessionEndReason {

    /** We closed the session ourselves; nothing to recover. */
    LOCAL_CLOSE,

    /**
     * The connected core is not the configured one. Reconnecting to the same address cannot help — the core has
     * to be located again, e.g. by discovery.
     */
    IDENTITY_MISMATCH,

    /**
     * The core answered the register request with a terminal error instead of keeping the exchange open. Seen
     * live as a bodyless {@code COMPLETE Unauthorized}; expected for revoked or otherwise unusable tokens.
     */
    REGISTRATION_REJECTED,

    /**
     * The connection died: remote close, send failure, undecodable or confused traffic, or watchdog silence. A
     * plain reconnect is the recovery.
     */
    CONNECTION_LOST
}
