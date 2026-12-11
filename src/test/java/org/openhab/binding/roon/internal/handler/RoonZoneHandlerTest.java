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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.roon.internal.RoonBindingConstants;
import org.openhab.binding.roon.internal.api.ApiTestSupport;
import org.openhab.binding.roon.internal.api.FakeRoonSession;
import org.openhab.binding.roon.internal.api.RoonTransport;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;
import org.openhab.binding.roon.internal.protocol.rpc.RpcTestSupport;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.NextPreviousType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PlayPauseType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.RawType;
import org.openhab.core.library.types.RewindFastforwardType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link RoonZoneHandler}: the mapping of mirrored zone state onto channels and Thing status.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonZoneHandlerTest {

    private static final String ZONE_ID = "1601aa";

    private final ThingUID bridgeUID = new ThingUID(RoonBindingConstants.THING_TYPE_CORE, "core");
    private final ThingUID thingUID = new ThingUID(RoonBindingConstants.THING_TYPE_ZONE, bridgeUID, "zone");

    private final Thing thing = mock(Thing.class);
    private final Bridge bridge = mock(Bridge.class);
    private final RoonCoreBridgeHandler coreHandler = mock(RoonCoreBridgeHandler.class);
    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);

    private final RoonTransport transport = new RoonTransport();
    private final FakeRoonSession session = new FakeRoonSession();

    private final List<ThingStatusInfo> statuses = new CopyOnWriteArrayList<>();
    private final Map<String, State> states = new HashMap<>();

    private final RoonZoneHandler handler = new RoonZoneHandler(thing);

    @BeforeEach
    public void setUp() {
        when(thing.getUID()).thenReturn(thingUID);
        when(thing.getBridgeUID()).thenReturn(bridgeUID);
        when(thing.getConfiguration()).thenReturn(new Configuration(Map.of("zoneId", ZONE_ID)));
        when(callback.getBridge(bridgeUID)).thenReturn(bridge);
        when(bridge.getStatus()).thenReturn(ThingStatus.ONLINE);
        when(bridge.getHandler()).thenReturn(coreHandler);
        when(coreHandler.getTransport()).thenReturn(transport);
        doAnswer(invocation -> {
            statuses.add(invocation.getArgument(1));
            return null;
        }).when(callback).statusUpdated(any(), any(ThingStatusInfo.class));
        doAnswer(invocation -> {
            ChannelUID channelUID = invocation.getArgument(0);
            states.put(channelUID.getId(), invocation.getArgument(1));
            return null;
        }).when(callback).stateUpdated(any(ChannelUID.class), any(State.class));
        handler.setCallback(callback);
        transport.attach(session);
    }

    private ThingStatusInfo lastStatus() {
        assertTrue(!statuses.isEmpty(), "expected a status update");
        return statuses.get(statuses.size() - 1);
    }

    private void streamPlayingZone() {
        session.stream("zones", "Subscribed", """
                {"zones":[{"zone_id":"%s","display_name":"Bedroom","state":"playing","queue_time_remaining":56,
                  "settings":{"loop":"disabled","shuffle":true,"auto_radio":true},
                  "now_playing":{"seek_position":89,"length":145,
                    "three_line":{"line1":"Track","line2":"Artist","line3":"Album"}}}]}
                """.formatted(ZONE_ID));
    }

    @Test
    public void missingZoneIdIsAConfigurationError() {
        when(thing.getConfiguration()).thenReturn(new Configuration(Map.of()));
        handler.initialize();
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
    }

    @Test
    public void aZoneAlreadyInTheMirrorRendersAtInitialize() {
        streamPlayingZone();
        handler.initialize();

        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(PlayPauseType.PLAY, states.get(RoonBindingConstants.CHANNEL_CONTROL));
        assertEquals(new StringType("playing"), states.get(RoonBindingConstants.CHANNEL_STATE));
        assertEquals(new StringType("Track"), states.get(RoonBindingConstants.CHANNEL_TITLE));
        assertEquals(new StringType("Artist"), states.get(RoonBindingConstants.CHANNEL_ARTIST));
        assertEquals(new StringType("Album"), states.get(RoonBindingConstants.CHANNEL_ALBUM));
        assertEquals(new QuantityType<>(145, Units.SECOND), states.get(RoonBindingConstants.CHANNEL_DURATION));
        assertEquals(new QuantityType<>(89, Units.SECOND), states.get(RoonBindingConstants.CHANNEL_POSITION));
        assertEquals(OnOffType.ON, states.get(RoonBindingConstants.CHANNEL_SHUFFLE));
        assertEquals(new StringType("disabled"), states.get(RoonBindingConstants.CHANNEL_REPEAT));
        assertEquals(new StringType("Bedroom"), states.get(RoonBindingConstants.CHANNEL_ZONE_NAME));
    }

    @Test
    public void anAbsentZoneIsOfflineUntilTheCoreReportsIt() {
        handler.initialize();
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.GONE, lastStatus().getStatusDetail());

        streamPlayingZone();
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(new StringType("Track"), states.get(RoonBindingConstants.CHANNEL_TITLE));
    }

    @Test
    public void underABridgeThatIsNotOnlineTheAbsentZoneIsTheBridgesDoing() {
        // nothing is reported while the core is not connected, at initialize just as on a later REFRESH
        when(bridge.getStatus()).thenReturn(ThingStatus.OFFLINE);
        handler.initialize();
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());

        statuses.clear();
        handler.handleCommand(new ChannelUID(thingUID, RoonBindingConstants.CHANNEL_TITLE), RefreshType.REFRESH);
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());
    }

    @Test
    public void aStoppedReplacementClearsTheMetadataChannels() {
        streamPlayingZone();
        handler.initialize();

        session.stream("zones", "Changed", """
                {"zones_changed":[{"zone_id":"%s","display_name":"Bedroom","state":"stopped",
                  "settings":{"loop":"disabled","shuffle":false,"auto_radio":true}}]}
                """.formatted(ZONE_ID));

        assertEquals(PlayPauseType.PAUSE, states.get(RoonBindingConstants.CHANNEL_CONTROL));
        assertEquals(new StringType("stopped"), states.get(RoonBindingConstants.CHANNEL_STATE));
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_TITLE));
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_ARTIST));
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_ALBUM));
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_DURATION));
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_POSITION));
        assertEquals(OnOffType.OFF, states.get(RoonBindingConstants.CHANNEL_SHUFFLE));
    }

    @Test
    public void seekTicksTouchOnlyThePositionChannel() {
        streamPlayingZone();
        handler.initialize();
        states.clear();

        session.stream("zones", "Changed", "{\"zones_seek_changed\":[{\"zone_id\":\"" + ZONE_ID
                + "\",\"seek_position\":90,\"queue_time_remaining\":55}]}");

        assertEquals(Map.of(RoonBindingConstants.CHANNEL_POSITION, new QuantityType<>(90, Units.SECOND)), states);
    }

    @Test
    public void eventsForOtherZonesAreIgnored() {
        streamPlayingZone();
        handler.initialize();
        states.clear();
        statuses.clear();

        session.stream("zones", "Changed", "{\"zones_added\":[{\"zone_id\":\"1601other\",\"state\":\"playing\"}]}");
        assertTrue(states.isEmpty());
        assertTrue(statuses.isEmpty());
    }

    @Test
    public void removalOfTheZoneGoesGone() {
        streamPlayingZone();
        handler.initialize();

        session.stream("zones", "Changed", "{\"zones_removed\":[\"" + ZONE_ID + "\"]}");
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.GONE, lastStatus().getStatusDetail());
    }

    @Test
    public void losingTheConnectionGoesOffline() {
        streamPlayingZone();
        handler.initialize();

        transport.detach();
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());
    }

    @Test
    public void aLateZoneEventCannotOutliveTheConnection() {
        streamPlayingZone();
        handler.initialize();
        transport.detach();
        states.clear();

        // an event already under way when the session ended, landing on its thread after the clear: rendering
        // what the event carries would put the Thing back ONLINE with stale state while nothing is connected
        handler.zoneUpdated(ApiTestSupport.zone("{\"zone_id\":\"" + ZONE_ID + "\",\"state\":\"playing\"}"));
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());
        assertTrue(states.isEmpty());
    }

    @Test
    public void bridgeStatusFlowsThrough() {
        streamPlayingZone();
        handler.initialize();

        // the framework updates the Bridge's status before it notifies the children
        when(bridge.getStatus()).thenReturn(ThingStatus.OFFLINE);
        handler.bridgeStatusChanged(
                new ThingStatusInfo(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, "core unreachable"));
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());

        when(bridge.getStatus()).thenReturn(ThingStatus.ONLINE);
        handler.bridgeStatusChanged(new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
    }

    @Test
    public void refreshRerendersFromTheMirror() {
        streamPlayingZone();
        handler.initialize();
        states.clear();

        handler.handleCommand(new ChannelUID(thingUID, RoonBindingConstants.CHANNEL_TITLE), RefreshType.REFRESH);
        assertEquals(new StringType("Track"), states.get(RoonBindingConstants.CHANNEL_TITLE));
    }

    @Test
    public void aNewlyLinkedChannelIsRenderedAtOnce() {
        streamPlayingZone();
        handler.initialize();
        states.clear();

        // nothing else would push the state to the new item before the next zone event, and on a paused
        // zone that can be a long way off
        handler.channelLinked(new ChannelUID(thingUID, RoonBindingConstants.CHANNEL_TITLE));
        assertEquals(new StringType("Track"), states.get(RoonBindingConstants.CHANNEL_TITLE));
    }

    // commands

    private void command(String channel, Command command) {
        handler.handleCommand(new ChannelUID(thingUID, channel), command);
    }

    /** Parses the expected wire body; JsonObject equality is member-wise, so key order plays no role. */
    private static JsonObject json(String body) {
        return JsonParser.parseString(body).getAsJsonObject();
    }

    private void assertOnlyRequest(String endpoint, String expectedBody) {
        FakeRoonSession.Requested request = session.onlyRequest();
        assertEquals("com.roonlabs.transport:2", request.service());
        assertEquals(endpoint, request.name());
        assertEquals(json(expectedBody), request.body());
        session.requests.clear();
    }

    @Test
    public void controlChannelCommandsMapToTheRoonVocabulary() {
        streamPlayingZone();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_CONTROL, PlayPauseType.PLAY);
        assertOnlyRequest("control", "{\"zone_or_output_id\":\"%s\",\"control\":\"play\"}".formatted(ZONE_ID));

        command(RoonBindingConstants.CHANNEL_CONTROL, PlayPauseType.PAUSE);
        assertOnlyRequest("control", "{\"zone_or_output_id\":\"%s\",\"control\":\"pause\"}".formatted(ZONE_ID));

        command(RoonBindingConstants.CHANNEL_CONTROL, NextPreviousType.NEXT);
        assertOnlyRequest("control", "{\"zone_or_output_id\":\"%s\",\"control\":\"next\"}".formatted(ZONE_ID));

        command(RoonBindingConstants.CHANNEL_CONTROL, NextPreviousType.PREVIOUS);
        assertOnlyRequest("control", "{\"zone_or_output_id\":\"%s\",\"control\":\"previous\"}".formatted(ZONE_ID));
    }

    @Test
    public void rewindAndFastforwardBecomeRelativeSeeks() {
        streamPlayingZone();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_CONTROL, RewindFastforwardType.REWIND);
        assertOnlyRequest("seek",
                "{\"zone_or_output_id\":\"%s\",\"how\":\"relative\",\"seconds\":-10}".formatted(ZONE_ID));

        command(RoonBindingConstants.CHANNEL_CONTROL, RewindFastforwardType.FASTFORWARD);
        assertOnlyRequest("seek",
                "{\"zone_or_output_id\":\"%s\",\"how\":\"relative\",\"seconds\":10}".formatted(ZONE_ID));
    }

    @Test
    public void positionCommandsSeekAbsolute() {
        streamPlayingZone();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_POSITION, new QuantityType<>(90, Units.SECOND));
        assertOnlyRequest("seek",
                "{\"zone_or_output_id\":\"%s\",\"how\":\"absolute\",\"seconds\":90}".formatted(ZONE_ID));

        // a time in another unit converts; a bare number means seconds
        command(RoonBindingConstants.CHANNEL_POSITION, new QuantityType<>(1.5, Units.MINUTE));
        assertOnlyRequest("seek",
                "{\"zone_or_output_id\":\"%s\",\"how\":\"absolute\",\"seconds\":90}".formatted(ZONE_ID));

        command(RoonBindingConstants.CHANNEL_POSITION, new DecimalType(42));
        assertOnlyRequest("seek",
                "{\"zone_or_output_id\":\"%s\",\"how\":\"absolute\",\"seconds\":42}".formatted(ZONE_ID));
    }

    @Test
    public void aPositionCommandThatIsNoTimeIsIgnored() {
        streamPlayingZone();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_POSITION, new QuantityType<>(5, Units.WATT));
        command(RoonBindingConstants.CHANNEL_POSITION, new StringType("half past"));
        assertTrue(session.requests.isEmpty());
    }

    @Test
    public void shuffleCommandsSendTheFlag() {
        streamPlayingZone();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_SHUFFLE, OnOffType.ON);
        assertOnlyRequest("change_settings", "{\"zone_or_output_id\":\"%s\",\"shuffle\":true}".formatted(ZONE_ID));

        command(RoonBindingConstants.CHANNEL_SHUFFLE, OnOffType.OFF);
        assertOnlyRequest("change_settings", "{\"zone_or_output_id\":\"%s\",\"shuffle\":false}".formatted(ZONE_ID));
    }

    @Test
    public void repeatCommandsSendTheModeAndRejectGarbage() {
        streamPlayingZone();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_REPEAT, new StringType("loop_one"));
        assertOnlyRequest("change_settings", "{\"zone_or_output_id\":\"%s\",\"loop\":\"loop_one\"}".formatted(ZONE_ID));

        // "next" is not a state, but the wire accepts it as a command: it cycles the modes
        command(RoonBindingConstants.CHANNEL_REPEAT, new StringType("next"));
        assertOnlyRequest("change_settings", "{\"zone_or_output_id\":\"%s\",\"loop\":\"next\"}".formatted(ZONE_ID));

        // an invalid mode sends nothing — and re-renders the real mode, because the framework has already
        // optimistically shown the invalid value on the channel
        states.clear();
        command(RoonBindingConstants.CHANNEL_REPEAT, new StringType("backwards"));
        assertTrue(session.requests.isEmpty());
        assertEquals(new StringType("disabled"), states.get(RoonBindingConstants.CHANNEL_REPEAT));
    }

    @Test
    public void stopChannelStopsOnOnOnly() {
        streamPlayingZone();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_STOP, OnOffType.OFF);
        assertTrue(session.requests.isEmpty());

        command(RoonBindingConstants.CHANNEL_STOP, OnOffType.ON);
        assertOnlyRequest("control", "{\"zone_or_output_id\":\"%s\",\"control\":\"stop\"}".formatted(ZONE_ID));
    }

    @Test
    public void commandsOnStateOnlyChannelsSendNothing() {
        streamPlayingZone();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_TITLE, new StringType("no"));
        command(RoonBindingConstants.CHANNEL_STATE, new StringType("playing"));
        command(RoonBindingConstants.CHANNEL_CONTROL, new StringType("play"));
        command(RoonBindingConstants.CHANNEL_SHUFFLE, new StringType("yes"));
        assertTrue(session.requests.isEmpty());
    }

    @Test
    public void commandsWithoutABridgeAreDroppedQuietly() {
        when(thing.getBridgeUID()).thenReturn(null);
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_CONTROL, PlayPauseType.PLAY);
        assertTrue(session.requests.isEmpty());
    }

    // album art

    private void linkAlbumArt() {
        when(callback.isChannelLinked(new ChannelUID(thingUID, RoonBindingConstants.CHANNEL_ALBUM_ART)))
                .thenReturn(true);
    }

    private void streamZoneWithArt(String imageKey) {
        session.stream("zones", "Changed", """
                {"zones_changed":[{"zone_id":"%s","display_name":"Bedroom","state":"playing",
                  "now_playing":{"seek_position":1,"length":145,"image_key":"%s",
                    "three_line":{"line1":"Track","line2":"Artist","line3":"Album"}}}]}
                """.formatted(ZONE_ID, imageKey));
    }

    private FakeRoonSession.Requested onlyImageRequest(String imageKey, int size) {
        FakeRoonSession.Requested request = session.onlyRequest();
        assertEquals("com.roonlabs.image:1", request.service());
        assertEquals("get_image", request.name());
        assertEquals(json(
                "{\"image_key\":\"%s\",\"scale\":\"fit\",\"width\":%d,\"height\":%d}".formatted(imageKey, size, size)),
                request.body());
        return request;
    }

    private static void answerImage(FakeRoonSession.Requested request, byte[] bytes, String contentType) {
        request.callback().onResponse(
                RpcTestSupport.response(MooMessage.complete("Success").requestId(9).body(bytes, contentType).build()));
    }

    @Test
    public void albumArtIsFetchedOnceAndRendered() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");

        byte[] jpeg = { (byte) 0xFF, (byte) 0xD8, 1, 2 };
        answerImage(onlyImageRequest("key-a", 500), jpeg, "image/jpeg");
        assertEquals(new RawType(jpeg, "image/jpeg"), states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));

        // the next event with the same key must neither fetch nor push the bytes again
        session.requests.clear();
        states.clear();
        streamZoneWithArt("key-a");
        assertTrue(session.requests.isEmpty());
        assertNull(states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
    }

    @Test
    public void aNewImageKeyRefetches() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        answerImage(session.onlyRequest(), new byte[] { 1 }, "image/jpeg");
        session.requests.clear();

        streamZoneWithArt("key-b");
        byte[] png = { (byte) 0x89, 'P', 'N', 'G' };
        answerImage(onlyImageRequest("key-b", 500), png, "image/png");
        assertEquals(new RawType(png, "image/png"), states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
    }

    @Test
    public void theArtSizeComesFromTheThingConfiguration() {
        when(thing.getConfiguration()).thenReturn(new Configuration(Map.of("zoneId", ZONE_ID, "albumArtSize", 1200)));
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        onlyImageRequest("key-a", 1200);
    }

    @Test
    public void aNonsenseArtSizeFallsBackToTheDefault() {
        // the XML bounds the value in the UI, but a hand-written .things file can carry anything
        when(thing.getConfiguration()).thenReturn(new Configuration(Map.of("zoneId", ZONE_ID, "albumArtSize", -5)));
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        onlyImageRequest("key-a", 500);
    }

    @Test
    public void aZoneWithoutArtRendersUndefAndFetchesNothing() {
        linkAlbumArt();
        handler.initialize();
        streamPlayingZone(); // its now_playing carries no image_key
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
        assertTrue(session.requests.isEmpty());
    }

    @Test
    public void anUnlinkedArtChannelIsNotFetched() {
        // isChannelLinked is not stubbed and thus false: fetching art nobody consumes would be waste
        handler.initialize();
        streamZoneWithArt("key-a");
        assertTrue(session.requests.isEmpty());

        // the link arrives later; the render catches up
        linkAlbumArt();
        handler.channelLinked(new ChannelUID(thingUID, RoonBindingConstants.CHANNEL_ALBUM_ART));
        onlyImageRequest("key-a", 500);
    }

    @Test
    public void aRefusedFetchGoesUndefAndIsNotRetriedUntilTheKeyChanges() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        session.answer(session.onlyRequest(), "InvalidRequest");
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));

        session.requests.clear();
        streamZoneWithArt("key-a");
        assertTrue(session.requests.isEmpty(), "asking again for a refused key would get the same answer");

        streamZoneWithArt("key-b");
        onlyImageRequest("key-b", 500);
    }

    @Test
    public void aRefreshFetchesTheArtAgain() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        byte[] jpeg = { 7, 7 };
        answerImage(session.onlyRequest(), jpeg, "image/jpeg");
        session.requests.clear();
        states.clear();

        // the handler keeps no copy of the bytes to answer a REFRESH from; it must ask the core again
        command(RoonBindingConstants.CHANNEL_ALBUM_ART, RefreshType.REFRESH);
        answerImage(onlyImageRequest("key-a", 500), jpeg, "image/jpeg");
        assertEquals(new RawType(jpeg, "image/jpeg"), states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
    }

    @Test
    public void aFurtherLinkOnTheArtChannelGetsTheArtDelivered() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        byte[] jpeg = { 7, 7 };
        answerImage(session.onlyRequest(), jpeg, "image/jpeg");
        session.requests.clear();
        states.clear();

        // the art is on show — for the items linked so far; one linked now holds nothing yet
        handler.channelLinked(new ChannelUID(thingUID, RoonBindingConstants.CHANNEL_ALBUM_ART));
        answerImage(onlyImageRequest("key-a", 500), jpeg, "image/jpeg");
        assertEquals(new RawType(jpeg, "image/jpeg"), states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
    }

    @Test
    public void aChangedArtSizeRefetchesTheCurrentArt() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        answerImage(onlyImageRequest("key-a", 500), new byte[] { 1 }, "image/jpeg");
        session.requests.clear();

        // a configuration change reaches the same handler instance as openHAB delivers it: thingUpdated, which
        // disposes and re-initializes it (openHAB 5 also refreshes its cached configuration there)
        when(thing.getConfiguration()).thenReturn(new Configuration(Map.of("zoneId", ZONE_ID, "albumArtSize", 1200)));
        handler.thingUpdated(thing);
        onlyImageRequest("key-a", 1200);
    }

    @Test
    public void anArtFetchFromBeforeAReconfigurationIsDropped() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        FakeRoonSession.Requested oldFetch = onlyImageRequest("key-a", 500);
        session.requests.clear();

        // the size changes while the 500 px fetch is still on the wire
        when(thing.getConfiguration()).thenReturn(new Configuration(Map.of("zoneId", ZONE_ID, "albumArtSize", 1200)));
        handler.thingUpdated(thing);
        FakeRoonSession.Requested newFetch = onlyImageRequest("key-a", 1200);
        session.requests.clear();

        // the old answer lands late: it must neither show nor disturb the fetch that replaced it
        answerImage(oldFetch, new byte[] { 5 }, "image/jpeg");
        assertNull(states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
        assertTrue(session.requests.isEmpty());

        byte[] current = { 12 };
        answerImage(newFetch, current, "image/jpeg");
        assertEquals(new RawType(current, "image/jpeg"), states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
    }

    @Test
    public void aStaleArtResponseIsDroppedAndNeverDuplicatesTheCurrentFetch() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        FakeRoonSession.Requested fetchA = session.onlyRequest();
        session.requests.clear();

        // the zone moves on while A is on the wire; B's fetch goes out at once
        streamZoneWithArt("key-b");
        FakeRoonSession.Requested fetchB = session.onlyRequest();
        session.requests.clear();

        // A lands late: obsolete bytes must not reach the channel, and B's running fetch must not be doubled
        answerImage(fetchA, new byte[] { 1 }, "image/jpeg");
        assertNull(states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
        assertTrue(session.requests.isEmpty());

        byte[] current = { 2 };
        answerImage(fetchB, current, "image/jpeg");
        assertEquals(new RawType(current, "image/jpeg"), states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
    }

    @Test
    public void aStaleResponseAfterTheCurrentOneLeavesTheShownArtAlone() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        FakeRoonSession.Requested fetchA = session.onlyRequest();
        session.requests.clear();

        streamZoneWithArt("key-b");
        FakeRoonSession.Requested fetchB = session.onlyRequest();
        session.requests.clear();

        // B overtakes A on the wire and is shown; A's late answer must change nothing
        byte[] current = { 2 };
        answerImage(fetchB, current, "image/jpeg");
        answerImage(fetchA, new byte[] { 1 }, "image/jpeg");
        assertEquals(new RawType(current, "image/jpeg"), states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
        assertTrue(session.requests.isEmpty());
    }

    @Test
    public void aLostFetchDecidesNothingAndTheNextEventRetries() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        session.onlyRequest().callback().onConnectionLost();
        assertNull(states.get(RoonBindingConstants.CHANNEL_ALBUM_ART), "an aborted fetch says nothing about the key");

        session.requests.clear();
        streamZoneWithArt("key-a");
        onlyImageRequest("key-a", 500);
    }

    @Test
    public void artStoppingMidFetchRendersUndefAndDropsTheLateResult() {
        linkAlbumArt();
        handler.initialize();
        streamZoneWithArt("key-a");
        FakeRoonSession.Requested fetchA = session.onlyRequest();

        // playback stops while the fetch is on the wire
        session.stream("zones", "Changed",
                "{\"zones_changed\":[{\"zone_id\":\"%s\",\"state\":\"stopped\"}]}".formatted(ZONE_ID));
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));

        answerImage(fetchA, new byte[] { 1 }, "image/jpeg");
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_ALBUM_ART));
    }

    @Test
    public void disposeStopsListening() {
        streamPlayingZone();
        handler.initialize();
        handler.dispose();
        states.clear();
        statuses.clear();

        session.stream("zones", "Changed", "{\"zones_removed\":[\"" + ZONE_ID + "\"]}");
        assertTrue(states.isEmpty());
        assertTrue(statuses.isEmpty());
    }
}
