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
 * One playback zone: a group of one or more outputs playing the same thing. A single-output zone's id is
 * derived from its output's id and is stable; grouping outputs forms a new zone with a new id, so grouped
 * zones come and go as the user regroups.
 *
 * <p>
 * The model carries what the binding's channels consume and grows as later steps need more; the core sends
 * considerably more than this.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonZone {

    /** The zone state the core reports for active playback. */
    public static final String STATE_PLAYING = "playing";
    /** The zone state the core reports while buffering toward playback. */
    public static final String STATE_LOADING = "loading";

    private final String zoneId;
    private final @Nullable String displayName;
    private final @Nullable String state;
    private final @Nullable RoonNowPlaying nowPlaying;
    private final @Nullable RoonZoneSettings settings;

    private RoonZone(String zoneId, @Nullable String displayName, @Nullable String state,
            @Nullable RoonNowPlaying nowPlaying, @Nullable RoonZoneSettings settings) {
        this.zoneId = zoneId;
        this.displayName = displayName;
        this.state = state;
        this.nowPlaying = nowPlaying;
        this.settings = settings;
    }

    /**
     * Parses a zone object.
     *
     * @return the zone, or {@code null} when the object carries no {@code zone_id} and thus cannot be used
     */
    static @Nullable RoonZone fromJson(JsonObject json) {
        String zoneId = JsonFields.string(json, "zone_id");
        if (zoneId == null) {
            return null;
        }
        JsonObject nowPlaying = JsonFields.object(json, "now_playing");
        JsonObject settings = JsonFields.object(json, "settings");
        return new RoonZone(zoneId, JsonFields.string(json, "display_name"), JsonFields.string(json, "state"),
                nowPlaying == null ? null : RoonNowPlaying.fromJson(nowPlaying),
                settings == null ? null : RoonZoneSettings.fromJson(settings));
    }

    /**
     * Returns the zone as patched by a {@code zones_seek_changed} event, which resends only the ticking
     * position. An event that carries none, or arrives while nothing is current, changes nothing.
     */
    RoonZone withSeek(@Nullable Long seekPositionSeconds) {
        RoonNowPlaying nowPlaying = this.nowPlaying;
        if (nowPlaying == null || seekPositionSeconds == null) {
            return this;
        }
        return new RoonZone(zoneId, displayName, state, nowPlaying.withSeekPosition(seekPositionSeconds), settings);
    }

    /** Returns the zone's id. Stable for a single-output zone; a new grouping means a new id. */
    public String getZoneId() {
        return zoneId;
    }

    /** Returns the zone's display name, or {@code null} if unstated. */
    public @Nullable String getDisplayName() {
        return displayName;
    }

    /**
     * Returns the playback state — {@link #STATE_PLAYING}, {@link #STATE_LOADING}, {@code paused} or
     * {@code stopped} (nothing queued up) — or {@code null} if unstated.
     */
    public @Nullable String getState() {
        return state;
    }

    /** Returns whether the zone is playing or about to be ({@code playing} or {@code loading}). */
    public boolean isPlaying() {
        String state = this.state;
        return STATE_PLAYING.equals(state) || STATE_LOADING.equals(state);
    }

    /** Returns what is playing, or {@code null} when nothing is current. */
    public @Nullable RoonNowPlaying getNowPlaying() {
        return nowPlaying;
    }

    /** Returns the zone's playback settings, or {@code null} if unstated. */
    public @Nullable RoonZoneSettings getSettings() {
        return settings;
    }

    @Override
    public String toString() {
        return "RoonZone [" + zoneId + " \"" + displayName + "\", " + state + "]";
    }
}
