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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for the transport model parsing. The fixture shapes mirror what the live core (Roon 2.71) actually
 * sends, with sanitized values: a stopped zone without {@code now_playing}, a playing zone with the three-line
 * rendering, a {@code db}-scaled volume, and fixed-volume outputs without a volume object.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonZoneModelTest {

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    public void parsesAPlayingZoneAsObservedLive() {
        RoonZone zone = RoonZone.fromJson(json("""
                {"zone_id":"1601aa","display_name":"Bedroom","outputs":[
                  {"output_id":"1701aa","zone_id":"1601aa","display_name":"Bedroom",
                   "volume":{"type":"db","min":-80,"max":0,"value":-6,"step":1,"is_muted":false,
                             "hard_limit_min":-80,"hard_limit_max":0,"soft_limit":0}}],
                 "state":"playing","queue_time_remaining":56,
                 "settings":{"loop":"disabled","shuffle":false,"auto_radio":true},
                 "now_playing":{"seek_position":89,"length":145,
                   "one_line":{"line1":"Acid Rain - Some Artist"},
                   "two_line":{"line1":"Acid Rain","line2":"Some Artist"},
                   "three_line":{"line1":"Acid Rain","line2":"Some Artist","line3":"Some Album"},
                   "image_key":"4c2b6b3dc8144fc94e352ab495919299"}}
                """));
        assertNotNull(zone);
        assertEquals("1601aa", zone.getZoneId());
        assertEquals("Bedroom", zone.getDisplayName());
        assertEquals("playing", zone.getState());
        assertTrue(zone.isPlaying());

        RoonNowPlaying nowPlaying = zone.getNowPlaying();
        assertNotNull(nowPlaying);
        assertEquals("Acid Rain", nowPlaying.getTitle());
        assertEquals("Some Artist", nowPlaying.getArtist());
        assertEquals("Some Album", nowPlaying.getAlbum());
        assertEquals(Long.valueOf(145), nowPlaying.getLengthSeconds());
        assertEquals(Long.valueOf(89), nowPlaying.getSeekPositionSeconds());
        assertEquals("4c2b6b3dc8144fc94e352ab495919299", nowPlaying.getImageKey());

        RoonZoneSettings settings = zone.getSettings();
        assertNotNull(settings);
        assertEquals(RoonZoneSettings.LOOP_DISABLED, settings.getLoop());
        assertFalse(settings.isShuffle());
    }

    @Test
    public void parsesOutputsAsObservedLive() {
        RoonOutput output = RoonOutput.fromJson(json("""
                {"output_id":"1701aa","zone_id":"1601aa","display_name":"Bedroom",
                 "volume":{"type":"db","min":-80,"max":0,"value":-6,"step":1,"is_muted":false,
                           "hard_limit_min":-80,"hard_limit_max":0,"soft_limit":0}}
                """));
        assertNotNull(output);
        assertEquals("1701aa", output.getOutputId());
        assertEquals("Bedroom", output.getDisplayName());
        RoonVolume volume = output.getVolume();
        assertNotNull(volume);
        assertFalse(volume.isMuted());
        assertEquals(Integer.valueOf(93), volume.asPercent());

        RoonOutput fixedVolume = RoonOutput
                .fromJson(json("{\"output_id\":\"1701bb\",\"zone_id\":\"1601bb\",\"display_name\":\"Game Room\"}"));
        assertNotNull(fixedVolume);
        assertNull(fixedVolume.getVolume(), "a fixed-volume output carries no volume object");
    }

    @Test
    public void aStoppedZoneHasNoNowPlaying() {
        RoonZone zone = RoonZone.fromJson(json("""
                {"zone_id":"1601bb","display_name":"Game Room","state":"stopped","queue_time_remaining":0,
                 "outputs":[{"output_id":"1701bb","zone_id":"1601bb","display_name":"Game Room"}],
                 "settings":{"loop":"disabled","shuffle":false,"auto_radio":true}}
                """));
        assertNotNull(zone);
        assertNull(zone.getNowPlaying());
        assertFalse(zone.isPlaying());
    }

    @Test
    public void titleFallsBackToShorterRenderingsWhenLinesAreMissing() {
        // the zone_added race can deliver sparse now_playing objects; take what is there
        RoonZone zone = RoonZone.fromJson(json("""
                {"zone_id":"1601cc","state":"loading",
                 "now_playing":{"one_line":{"line1":"Radio Stream"}}}
                """));
        assertNotNull(zone);
        assertTrue(zone.isPlaying(), "loading counts as playing");
        RoonNowPlaying nowPlaying = zone.getNowPlaying();
        assertNotNull(nowPlaying);
        assertEquals("Radio Stream", nowPlaying.getTitle());
        assertNull(nowPlaying.getArtist());
        assertNull(nowPlaying.getAlbum());
        assertNull(nowPlaying.getLengthSeconds(), "live radio has no length");
    }

    @Test
    public void zoneWithoutAnIdIsRejected() {
        assertNull(RoonZone.fromJson(json("{\"display_name\":\"nameless\"}")));
        assertNull(RoonOutput.fromJson(json("{\"display_name\":\"nameless\"}")));
    }

    @Test
    public void malformedFieldShapesAreToleratedFieldByField() {
        RoonZone zone = RoonZone.fromJson(json("""
                {"zone_id":"1601dd","display_name":42,"state":["odd"],"outputs":"not-an-array",
                 "now_playing":"not-an-object","settings":{"loop":7,"shuffle":"yes"},
                 "queue_time_remaining":"soon"}
                """));
        assertNotNull(zone);
        assertEquals("42", zone.getDisplayName(), "a primitive is read as its string rendering");
        assertNull(zone.getState());
        assertNull(zone.getNowPlaying());
        RoonZoneSettings settings = zone.getSettings();
        assertNotNull(settings);
        assertFalse(settings.isShuffle());
    }

    @Test
    public void seekPatchReplacesOnlyTheTickingPosition() {
        RoonZone zone = RoonZone.fromJson(json("""
                {"zone_id":"1601aa","state":"playing","queue_time_remaining":56,
                 "now_playing":{"seek_position":89,"length":145,
                   "three_line":{"line1":"Track","line2":"Artist","line3":"Album"}}}
                """));
        assertNotNull(zone);
        RoonZone patched = zone.withSeek(90L);
        RoonNowPlaying nowPlaying = patched.getNowPlaying();
        assertNotNull(nowPlaying);
        assertEquals(Long.valueOf(90), nowPlaying.getSeekPositionSeconds());
        assertEquals("Track", nowPlaying.getTitle(), "everything else stays");
        assertEquals(Long.valueOf(145), nowPlaying.getLengthSeconds());

        RoonNowPlaying unchanged = zone.withSeek(null).getNowPlaying();
        assertNotNull(unchanged);
        assertEquals(Long.valueOf(89), unchanged.getSeekPositionSeconds(), "a tick without a position changes nothing");
    }

    @Test
    public void volumePercentMapsTheNativeScale() {
        RoonVolume db = RoonVolume
                .fromJson(json("{\"type\":\"db\",\"min\":-80,\"max\":0,\"value\":-6,\"step\":1,\"is_muted\":false}"));
        assertEquals(Integer.valueOf(93), db.asPercent(), "-6 in -80..0 is 92.5%, rounded half up");

        RoonVolume number = RoonVolume
                .fromJson(json("{\"type\":\"number\",\"min\":0,\"max\":100,\"value\":37.4,\"is_muted\":true}"));
        assertEquals(Integer.valueOf(37), number.asPercent(), "fractional values arrive and are rounded");
        assertTrue(number.isMuted());

        RoonVolume incremental = RoonVolume.fromJson(json("{\"type\":\"incremental\"}"));
        assertNull(incremental.asPercent(), "an incremental control has no absolute value to map");

        RoonVolume degenerate = RoonVolume.fromJson(json("{\"type\":\"number\",\"min\":5,\"max\":5,\"value\":5}"));
        assertNull(degenerate.asPercent(), "an empty range cannot be mapped");

        RoonVolume outOfRange = RoonVolume.fromJson(json("{\"type\":\"number\",\"min\":0,\"max\":100,\"value\":140}"));
        assertEquals(Integer.valueOf(100), outOfRange.asPercent(), "values outside the stated range are clamped");
    }

    @Test
    public void volumeNativeForPercentScalesOntoTheDeviceRange() {
        // the live core's db output: -80..0 in whole-number steps
        RoonVolume db = RoonVolume
                .fromJson(json("{\"type\":\"db\",\"min\":-80,\"max\":0,\"value\":-6,\"step\":1,\"is_muted\":false}"));
        assertEquals(Long.valueOf(-80), db.nativeForPercent(0));
        assertEquals(Long.valueOf(-60), db.nativeForPercent(25));
        assertEquals(Long.valueOf(-40), db.nativeForPercent(50));
        assertEquals(Long.valueOf(0), db.nativeForPercent(100));
        assertEquals(Long.valueOf(-79), db.nativeForPercent(1), "80 whole steps against 101 percent points round");

        // number scales are not always 0..100: a 1..99 device appears in the first-party documentation
        RoonVolume offsetNumber = RoonVolume
                .fromJson(json("{\"type\":\"number\",\"min\":1,\"max\":99,\"value\":65,\"step\":1}"));
        assertEquals(Long.valueOf(1), offsetNumber.nativeForPercent(0));
        assertEquals(Long.valueOf(99), offsetNumber.nativeForPercent(100));

        // a fractional-step device takes the exact scaled value; the core snaps it to its own grid
        RoonVolume halfStepped = RoonVolume
                .fromJson(json("{\"type\":\"number\",\"min\":0,\"max\":100,\"value\":50,\"step\":0.5}"));
        assertEquals(Double.valueOf(37.5), halfStepped.nativeForPercent(37.5));
        RoonVolume halfDb = RoonVolume
                .fromJson(json("{\"type\":\"db\",\"min\":-80,\"max\":0,\"value\":-50.5,\"step\":0.5}"));
        Number halfDbValue = halfDb.nativeForPercent(37);
        assertNotNull(halfDbValue);
        assertTrue(halfDbValue instanceof Double, "no whole-number rounding on a fractional-step device");
        assertEquals(-50.4, halfDbValue.doubleValue(), 1e-9);

        // an unstated step is treated as whole-numbered, the overwhelmingly common device shape
        RoonVolume stepless = RoonVolume.fromJson(json("{\"type\":\"number\",\"min\":0,\"max\":100,\"value\":37}"));
        assertEquals(Long.valueOf(42), stepless.nativeForPercent(41.7));

        // whole-number rounding must never leave the device's stated bounds
        RoonVolume fractionalBound = RoonVolume
                .fromJson(json("{\"type\":\"db\",\"min\":-80,\"max\":-0.5,\"value\":-6,\"step\":1}"));
        assertEquals(Double.valueOf(-0.5), fractionalBound.nativeForPercent(100));

        RoonVolume incremental = RoonVolume.fromJson(json("{\"type\":\"incremental\"}"));
        assertNull(incremental.nativeForPercent(50), "an incremental control has no absolute scale");

        RoonVolume degenerate = RoonVolume.fromJson(json("{\"type\":\"number\",\"min\":5,\"max\":5,\"value\":5}"));
        assertNull(degenerate.nativeForPercent(50), "an empty range cannot be mapped");

        // callers hand in 0..100, but out-of-range input clamps rather than extrapolates
        assertEquals(Long.valueOf(0), db.nativeForPercent(120));
        assertEquals(Long.valueOf(-80), db.nativeForPercent(-5));
    }
}
