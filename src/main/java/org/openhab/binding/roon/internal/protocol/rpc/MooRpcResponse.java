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
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;
import org.openhab.binding.roon.internal.protocol.moo.MooVerb;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * One response received on an exchange this side opened: a {@code CONTINUE} (the exchange stays open — possibly
 * forever, as with {@code Registered}) or the terminal {@code COMPLETE}.
 *
 * <p>
 * The body stays raw bytes; {@link #jsonBody()} parses it on demand. The image service answers with raw
 * JPEG/PNG bytes, so callers must not assume every body is JSON.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class MooRpcResponse {

    /** Response name the core uses for a granted request. */
    public static final String NAME_SUCCESS = "Success";
    /** Response name the core uses when the request needs an authorization it does not have. */
    public static final String NAME_UNAUTHORIZED = "Unauthorized";
    /** Response name the core uses for a request it does not understand. */
    public static final String NAME_INVALID_REQUEST = "InvalidRequest";

    private final MooMessage message;

    MooRpcResponse(MooMessage message) {
        this.message = message;
    }

    /** Returns the response name, e.g. {@code Success}, {@code Registered}, {@code Changed}. */
    public String getName() {
        return message.getName();
    }

    /** Returns whether this is the terminal {@code COMPLETE} of the exchange. */
    public boolean isComplete() {
        return message.getVerb() == MooVerb.COMPLETE;
    }

    /** Returns whether the response is named {@value #NAME_SUCCESS}. */
    public boolean isSuccess() {
        return NAME_SUCCESS.equals(message.getName());
    }

    /** Returns the underlying message. */
    public MooMessage getMessage() {
        return message;
    }

    /**
     * Returns the body parsed as a JSON object.
     *
     * <p>
     * The live core omits the body entirely on some responses (its {@code Unauthorized} and
     * {@code InvalidRequest} errors are bodyless), so absence is an expected case, not an error.
     *
     * @return the parsed body, or {@code null} if the message has no JSON body
     * @throws MooRpcException if the body claims to be JSON but is not a well-formed JSON object
     */
    public @Nullable JsonObject jsonBody() throws MooRpcException {
        if (!message.hasJsonBody()) {
            return null;
        }
        String text = message.bodyAsUtf8();
        if (text == null) {
            return null;
        }
        try {
            return JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new MooRpcException("Malformed JSON body in " + message, e);
        }
    }

    @Override
    public String toString() {
        return message.toString();
    }
}
