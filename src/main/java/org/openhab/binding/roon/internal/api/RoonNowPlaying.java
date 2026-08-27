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
 * What a zone is currently playing. The core describes it redundantly as one-, two-, and three-line renderings;
 * the three-line form is title / artist / album, and the shorter forms are the fallback when a longer one is
 * missing a line. May be sparsely populated — a fresh {@code zones_added} is known to arrive before the core
 * has filled everything in.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonNowPlaying {

    private final @Nullable String title;
    private final @Nullable String artist;
    private final @Nullable String album;
    private final @Nullable Long lengthSeconds;
    private final @Nullable Long seekPositionSeconds;
    private final @Nullable String imageKey;

    RoonNowPlaying(@Nullable String title, @Nullable String artist, @Nullable String album,
            @Nullable Long lengthSeconds, @Nullable Long seekPositionSeconds, @Nullable String imageKey) {
        this.title = title;
        this.artist = artist;
        this.album = album;
        this.lengthSeconds = lengthSeconds;
        this.seekPositionSeconds = seekPositionSeconds;
        this.imageKey = imageKey;
    }

    /** Parses a {@code now_playing} object. */
    static RoonNowPlaying fromJson(JsonObject json) {
        JsonObject threeLine = JsonFields.object(json, "three_line");
        JsonObject twoLine = JsonFields.object(json, "two_line");
        JsonObject oneLine = JsonFields.object(json, "one_line");
        String title = firstLine(threeLine, twoLine, oneLine, "line1");
        String artist = firstLine(threeLine, twoLine, null, "line2");
        String album = threeLine == null ? null : JsonFields.string(threeLine, "line3");
        return new RoonNowPlaying(title, artist, album, JsonFields.number(json, "length"),
                JsonFields.number(json, "seek_position"), JsonFields.string(json, "image_key"));
    }

    private static @Nullable String firstLine(@Nullable JsonObject first, @Nullable JsonObject second,
            @Nullable JsonObject third, String line) {
        for (JsonObject candidate : new JsonObject[] { first, second, third }) {
            if (candidate != null) {
                String value = JsonFields.string(candidate, line);
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    /** Returns a copy with the seek position replaced, as a {@code zones_seek_changed} event dictates. */
    RoonNowPlaying withSeekPosition(long seekPositionSeconds) {
        return new RoonNowPlaying(title, artist, album, lengthSeconds, seekPositionSeconds, imageKey);
    }

    /** Returns the track title, or {@code null} if the core has not (yet) said. */
    public @Nullable String getTitle() {
        return title;
    }

    /** Returns the artist, or {@code null} if the core has not (yet) said. */
    public @Nullable String getArtist() {
        return artist;
    }

    /** Returns the album, or {@code null} if the core has not (yet) said. */
    public @Nullable String getAlbum() {
        return album;
    }

    /** Returns the track length in seconds, or {@code null} when unknown (live radio has none). */
    public @Nullable Long getLengthSeconds() {
        return lengthSeconds;
    }

    /** Returns the playback position in seconds, or {@code null} when unknown. */
    public @Nullable Long getSeekPositionSeconds() {
        return seekPositionSeconds;
    }

    /** Returns the key for the cover art in the image service, or {@code null} if there is none. */
    public @Nullable String getImageKey() {
        return imageKey;
    }

    @Override
    public String toString() {
        return "RoonNowPlaying [" + title + " / " + artist + " / " + album + ", " + seekPositionSeconds + "/"
                + lengthSeconds + "s]";
    }
}
