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
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;

import com.google.gson.JsonObject;

/**
 * A {@code REQUEST} the core sent to us, with the means to answer it. Responses echo the core's request id —
 * the core numbers its own requests independently of ours, so the two id spaces never mix.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class MooIncomingRequest {

    private final MooRpcConnection connection;
    private final MooMessage message;

    MooIncomingRequest(MooRpcConnection connection, MooMessage message) {
        this.connection = connection;
        this.message = message;
    }

    /** Returns the requested service, e.g. {@code com.roonlabs.ping:1}. */
    public String getService() {
        String service = message.getService();
        return service == null ? "" : service;
    }

    /** Returns the requested name within the service, e.g. {@code ping}. */
    public String getName() {
        return message.getName();
    }

    /** Returns the underlying message. */
    public MooMessage getMessage() {
        return message;
    }

    /**
     * Answers with a terminal {@code COMPLETE}, ending the exchange.
     *
     * @param name the response name, e.g. {@code Success}
     * @param body the JSON body, or {@code null} for a bodyless response
     * @throws IOException if the connection cannot send
     */
    public void sendComplete(String name, @Nullable JsonObject body) throws IOException {
        connection.sendResponse(MooMessage.complete(name), message.getRequestId(), body);
    }

    /**
     * Answers with a non-final {@code CONTINUE}; the exchange stays open.
     *
     * @param name the response name, e.g. {@code Changed}
     * @param body the JSON body, or {@code null} for a bodyless response
     * @throws IOException if the connection cannot send
     */
    public void sendContinue(String name, @Nullable JsonObject body) throws IOException {
        connection.sendResponse(MooMessage.continuation(name), message.getRequestId(), body);
    }

    @Override
    public String toString() {
        return message.toString();
    }
}
