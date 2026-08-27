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

import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcCallback;

import com.google.gson.JsonObject;

/**
 * A live (or spent) session with a Roon core, as its consumers see it. {@link RoonCoreSession} is the real
 * implementation; the indirection keeps consumers testable.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface RoonSession {

    /** Returns the core's identity, known once the info response has arrived. */
    @Nullable
    RoonCoreInfo getCoreInfo();

    /** Returns whether the core currently has us registered. */
    boolean isRegistered();

    /** Returns whether the session has ended. */
    boolean isEnded();

    /**
     * Opens an exchange with the core; the API the service layers (transport, browse, image) build on.
     *
     * @param service the target service, e.g. {@code com.roonlabs.transport:2}
     * @param name the endpoint name within the service
     * @param body the JSON body, or {@code null} for a bodyless request
     * @param callback receives every response of the exchange
     * @throws IOException if the session cannot send
     */
    void request(String service, String name, @Nullable JsonObject body, MooRpcCallback callback) throws IOException;

    /**
     * Opens a subscription: a {@code subscribe_<name>} exchange that stays open and streams
     * {@code CONTINUE Subscribed} (the full initial state) followed by any number of {@code CONTINUE Changed}
     * events. The session assigns the {@code subscription_key} that identifies the subscription to the core.
     *
     * @param service the target service, e.g. {@code com.roonlabs.transport:2}
     * @param name the subscription name the service defines, e.g. {@code zones} — the wire endpoints
     *            {@code subscribe_zones}/{@code unsubscribe_zones} are derived from it
     * @param args extra arguments some subscriptions take, or {@code null} for none
     * @param callback receives every response of the subscribe exchange
     * @return a handle to end the subscription with
     * @throws IOException if the session cannot send
     */
    RoonSubscription subscribe(String service, String name, @Nullable JsonObject args, MooRpcCallback callback)
            throws IOException;

    /** Ends the session deliberately. Idempotent. */
    void close();
}
