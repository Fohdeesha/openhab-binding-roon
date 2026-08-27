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
import org.openhab.binding.roon.internal.api.FakeRoonSession;
import org.openhab.binding.roon.internal.api.RoonTransport;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PlayPauseType;
import org.openhab.core.library.types.QuantityType;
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
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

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
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());

        streamPlayingZone();
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(new StringType("Track"), states.get(RoonBindingConstants.CHANNEL_TITLE));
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
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());
    }

    @Test
    public void bridgeStatusFlowsThrough() {
        streamPlayingZone();
        handler.initialize();

        handler.bridgeStatusChanged(
                new ThingStatusInfo(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, "core unreachable"));
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());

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
