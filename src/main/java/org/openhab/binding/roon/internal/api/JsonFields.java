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
package org.openhab.binding.roon.internal.api;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Tolerant field access for the core's JSON: any field may be absent or of an unexpected shape without failing
 * the whole message, because the wire format shifts across Roon releases and some fields are genuinely optional
 * ({@code now_playing} on a stopped zone, {@code volume} on a fixed-volume output).
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
final class JsonFields {

    private JsonFields() {
    }

    static @Nullable String string(JsonObject object, String name) {
        JsonElement element = object.get(name);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : null;
    }

    static @Nullable Long number(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        // Roon has been seen sending fractional values where integers are expected (volume, most famously);
        // seconds-valued fields are carried as whole numbers, so rounding is the safe reading
        return Math.round(element.getAsDouble());
    }

    static @Nullable Double decimal(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        return element.getAsDouble();
    }

    /** Returns the boolean field, or {@code false} when it is absent or not a boolean. */
    static boolean bool(JsonObject object, String name) {
        JsonElement element = object.get(name);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()
                && element.getAsBoolean();
    }

    static @Nullable JsonObject object(JsonObject object, String name) {
        JsonElement element = object.get(name);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }
}
