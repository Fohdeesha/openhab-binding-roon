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
package org.openhab.binding.roon.internal.handler;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Configuration of a {@code roon:zone} Thing.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonZoneConfiguration {

    /** The album art size used when the configuration carries none (or nonsense from a hand-written file). */
    public static final int DEFAULT_ALBUM_ART_SIZE = 500;

    /**
     * The largest album art size served, matching the XML-declared maximum. The XML bound only guards the UI
     * path — a hand-written .things file can carry anything, and the core upscales to whatever is asked
     * (live-verified), so an unbounded size could exceed the transport's 16 MiB frame cap and kill the session
     * on every fetch.
     */
    public static final int MAX_ALBUM_ART_SIZE = 2000;

    /** Id of the zone on the core; filled by discovery. */
    public String zoneId = "";

    /** Size of the bounding square the album art is fetched to fit, in pixels. */
    public int albumArtSize = DEFAULT_ALBUM_ART_SIZE;

    /** Returns the configured zone id, or {@code null} if not configured. */
    public @Nullable String zoneIdOrNull() {
        String value = zoneId.trim();
        return value.isEmpty() ? null : value;
    }

    /**
     * Returns the configured album art size, bounded to what the connection can serve: nonsense a .things file
     * could carry falls back to the default, and an oversized value is capped at {@link #MAX_ALBUM_ART_SIZE}.
     */
    public int albumArtSizeOrDefault() {
        if (albumArtSize < 1) {
            return DEFAULT_ALBUM_ART_SIZE;
        }
        return Math.min(albumArtSize, MAX_ALBUM_ART_SIZE);
    }
}
