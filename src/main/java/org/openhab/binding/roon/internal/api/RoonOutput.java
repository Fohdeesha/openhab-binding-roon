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
 * One audio output. Outputs are the durable endpoints: an output id stays the same however zones are grouped
 * and regrouped around it. Fixed-volume outputs carry no volume object at all.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonOutput {

    private final String outputId;
    private final @Nullable String zoneId;
    private final @Nullable String displayName;
    private final @Nullable RoonVolume volume;

    RoonOutput(String outputId, @Nullable String zoneId, @Nullable String displayName, @Nullable RoonVolume volume) {
        this.outputId = outputId;
        this.zoneId = zoneId;
        this.displayName = displayName;
        this.volume = volume;
    }

    /**
     * Parses an output object.
     *
     * @return the output, or {@code null} when the object carries no {@code output_id} and thus cannot be used
     */
    static @Nullable RoonOutput fromJson(JsonObject json) {
        String outputId = JsonFields.string(json, "output_id");
        if (outputId == null) {
            return null;
        }
        JsonObject volume = JsonFields.object(json, "volume");
        return new RoonOutput(outputId, JsonFields.string(json, "zone_id"), JsonFields.string(json, "display_name"),
                volume == null ? null : RoonVolume.fromJson(volume));
    }

    /** Returns the output's id, stable across grouping changes and core restarts. */
    public String getOutputId() {
        return outputId;
    }

    /** Returns the id of the zone the output currently belongs to, or {@code null} if unstated. */
    public @Nullable String getZoneId() {
        return zoneId;
    }

    /** Returns the output's display name, or {@code null} if unstated. */
    public @Nullable String getDisplayName() {
        return displayName;
    }

    /** Returns the volume control state, or {@code null} for a fixed-volume output. */
    public @Nullable RoonVolume getVolume() {
        return volume;
    }

    @Override
    public String toString() {
        return "RoonOutput [" + outputId + " \"" + displayName + "\", zone=" + zoneId + ", volume=" + volume + "]";
    }
}
