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

import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;

import com.google.gson.JsonParser;

/**
 * Lets tests outside this package construct the package-parsed model types from JSON.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class ApiTestSupport {

    private ApiTestSupport() {
    }

    /** Parses a zone object the way the transport mirror would. */
    public static RoonZone zone(String json) {
        return Objects.requireNonNull(RoonZone.fromJson(JsonParser.parseString(json).getAsJsonObject()));
    }

    /** Parses an output object the way the transport mirror would. */
    public static RoonOutput output(String json) {
        return Objects.requireNonNull(RoonOutput.fromJson(JsonParser.parseString(json).getAsJsonObject()));
    }
}
