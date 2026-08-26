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
import org.eclipse.jdt.annotation.Nullable;

/**
 * The verb of a MOO message: the token between the protocol version and the path on the first line of a frame.
 *
 * <p>
 * A {@code REQUEST} opens a new exchange under a fresh request id and is addressed to a service endpoint. Either
 * peer may send one — the Roon core itself sends requests, for example on its ping service. The other two verbs
 * are responses and echo the id of the request they answer: {@code CONTINUE} is a non-final response (used for
 * subscription events, which keep flowing until the exchange ends) and {@code COMPLETE} ends the exchange.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public enum MooVerb {
    /** Opens a new exchange; addressed to a {@code service/name} endpoint. */
    REQUEST,
    /** A non-final response to an earlier request; the exchange stays open. */
    CONTINUE,
    /** The final response to an earlier request; the exchange is over. */
    COMPLETE;

    /**
     * Resolves a wire token to its verb. Tokens are matched exactly; the wire format is case sensitive.
     *
     * @param token the token as it appeared on the wire, e.g. {@code "REQUEST"}
     * @return the matching verb, or {@code null} if the token is not a known verb
     */
    public static @Nullable MooVerb fromWire(String token) {
        for (MooVerb verb : values()) {
            if (verb.name().equals(token)) {
                return verb;
            }
        }
        return null;
    }
}
