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

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link RoonZoneConfiguration}'s bounds. The XML declares 100–2000 px for the album art size, but
 * that only guards the UI path — a hand-written .things file can carry anything.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonZoneConfigurationTest {

    @Test
    public void aSensibleAlbumArtSizePassesThrough() {
        RoonZoneConfiguration config = new RoonZoneConfiguration();
        config.albumArtSize = 750;
        assertEquals(750, config.albumArtSizeOrDefault());
    }

    @Test
    public void nonsenseFallsBackToTheDefault() {
        RoonZoneConfiguration config = new RoonZoneConfiguration();
        config.albumArtSize = 0;
        assertEquals(RoonZoneConfiguration.DEFAULT_ALBUM_ART_SIZE, config.albumArtSizeOrDefault());
        config.albumArtSize = -500;
        assertEquals(RoonZoneConfiguration.DEFAULT_ALBUM_ART_SIZE, config.albumArtSizeOrDefault());
    }

    @Test
    public void anOversizedAlbumArtSizeIsCappedNotServed() {
        // the core upscales to whatever is asked (live-verified), so an unbounded size could exceed the
        // transport's 16 MiB frame cap and kill the session on every fetch — a reconnect loop, not one bad fetch
        RoonZoneConfiguration config = new RoonZoneConfiguration();
        config.albumArtSize = 999999;
        assertEquals(RoonZoneConfiguration.MAX_ALBUM_ART_SIZE, config.albumArtSizeOrDefault());
    }
}
