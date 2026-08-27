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

import com.google.gson.JsonObject;

/**
 * A zone's playback settings.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonZoneSettings {

    /** Loop mode: repeat nothing. */
    public static final String LOOP_DISABLED = "disabled";
    /** Loop mode: repeat the queue. */
    public static final String LOOP_ALL = "loop";
    /** Loop mode: repeat the current track. */
    public static final String LOOP_ONE = "loop_one";

    private final @Nullable String loop;
    private final boolean shuffle;
    private final boolean autoRadio;

    RoonZoneSettings(@Nullable String loop, boolean shuffle, boolean autoRadio) {
        this.loop = loop;
        this.shuffle = shuffle;
        this.autoRadio = autoRadio;
    }

    /** Parses a {@code settings} object. */
    static RoonZoneSettings fromJson(JsonObject json) {
        return new RoonZoneSettings(JsonFields.string(json, "loop"), JsonFields.bool(json, "shuffle", false),
                JsonFields.bool(json, "auto_radio", false));
    }

    /** Returns the loop mode: {@code disabled}, {@code loop}, or {@code loop_one}; {@code null} if unstated. */
    public @Nullable String getLoop() {
        return loop;
    }

    /** Returns whether shuffle is on. */
    public boolean isShuffle() {
        return shuffle;
    }

    /** Returns whether Roon Radio takes over when the queue runs out. */
    public boolean isAutoRadio() {
        return autoRadio;
    }

    @Override
    public String toString() {
        return "RoonZoneSettings [loop=" + loop + ", shuffle=" + shuffle + ", autoRadio=" + autoRadio + "]";
    }
}
