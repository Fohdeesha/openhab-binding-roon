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
import org.eclipse.jdt.annotation.Nullable;

/**
 * Receives a {@link RoonCoreSession}'s lifecycle events. Events run on connection or scheduler threads and must
 * not block; {@link #onEnded} is the exactly-once terminal event.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface RoonSessionListener {

    /**
     * The register request has been submitted. Without a token this stays the state until a human approves the
     * extension in Roon under <em>Settings → Extensions</em> — possibly forever. With a token, registration
     * normally follows within milliseconds.
     *
     * @param coreInfo the connected core's identity
     * @param withToken whether a persisted token was presented
     */
    void onRegistrationPending(RoonCoreInfo coreInfo, boolean withToken);

    /**
     * The core has (re-)registered this extension. May fire more than once per session; persist the token every
     * time.
     *
     * @param session the session that registered, ready for requests and subscriptions — passed so that the
     *            listener never has to correlate the event with a session reference it stored elsewhere
     * @param registration the registration content
     */
    void onRegistered(RoonSession session, RoonRegistration registration);

    /**
     * The session is over. Fires exactly once, whatever the cause, including local close.
     *
     * @param reason the classified cause, driving the reconnect policy
     * @param detail a short human-readable explanation for logs and Thing status, or {@code null}
     */
    void onEnded(RoonSessionEndReason reason, @Nullable String detail);
}
