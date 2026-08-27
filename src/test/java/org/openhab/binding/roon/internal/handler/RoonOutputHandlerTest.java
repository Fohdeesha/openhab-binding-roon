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
import org.openhab.core.library.types.PercentType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Tests for {@link RoonOutputHandler}: the mapping of mirrored output state onto the volume and mute channels,
 * across the volume scales the devices use.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonOutputHandlerTest {

    private static final String OUTPUT_ID = "1701aa";

    private final ThingUID bridgeUID = new ThingUID(RoonBindingConstants.THING_TYPE_CORE, "core");
    private final ThingUID thingUID = new ThingUID(RoonBindingConstants.THING_TYPE_OUTPUT, bridgeUID, "output");

    private final Thing thing = mock(Thing.class);
    private final Bridge bridge = mock(Bridge.class);
    private final RoonCoreBridgeHandler coreHandler = mock(RoonCoreBridgeHandler.class);
    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);

    private final RoonTransport transport = new RoonTransport();
    private final FakeRoonSession session = new FakeRoonSession();

    private final List<ThingStatusInfo> statuses = new CopyOnWriteArrayList<>();
    private final Map<String, State> states = new HashMap<>();

    private final RoonOutputHandler handler = new RoonOutputHandler(thing);

    @BeforeEach
    public void setUp() {
        when(thing.getUID()).thenReturn(thingUID);
        when(thing.getBridgeUID()).thenReturn(bridgeUID);
        when(thing.getConfiguration()).thenReturn(new Configuration(Map.of("outputId", OUTPUT_ID)));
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

    @Test
    public void missingOutputIdIsAConfigurationError() {
        when(thing.getConfiguration()).thenReturn(new Configuration(Map.of()));
        handler.initialize();
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
    }

    @Test
    public void aDbScaledVolumeRendersAsPercentAndFollowsChanges() {
        session.stream("outputs", "Subscribed", """
                {"outputs":[{"output_id":"%s","zone_id":"1601aa","display_name":"Bedroom",
                  "volume":{"type":"db","min":-80,"max":0,"value":-6,"step":1,"is_muted":false}}]}
                """.formatted(OUTPUT_ID));
        handler.initialize();

        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(new PercentType(93), states.get(RoonBindingConstants.CHANNEL_VOLUME));
        assertEquals(OnOffType.OFF, states.get(RoonBindingConstants.CHANNEL_MUTE));

        // volume changes stream in as outputs_changed
        session.stream("outputs", "Changed", """
                {"outputs_changed":[{"output_id":"%s","zone_id":"1601aa","display_name":"Bedroom",
                  "volume":{"type":"db","min":-80,"max":0,"value":-40,"step":1,"is_muted":true}}]}
                """.formatted(OUTPUT_ID));
        assertEquals(new PercentType(50), states.get(RoonBindingConstants.CHANNEL_VOLUME));
        assertEquals(OnOffType.ON, states.get(RoonBindingConstants.CHANNEL_MUTE));
    }

    @Test
    public void aFixedVolumeOutputIsOnlineWithUndefinedControls() {
        session.stream("outputs", "Subscribed",
                "{\"outputs\":[{\"output_id\":\"" + OUTPUT_ID + "\",\"zone_id\":\"1601aa\",\"display_name\":\"TV\"}]}");
        handler.initialize();

        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_VOLUME));
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_MUTE));
    }

    @Test
    public void anIncrementalVolumeShowsMuteButNoLevel() {
        session.stream("outputs", "Subscribed", """
                {"outputs":[{"output_id":"%s","zone_id":"1601aa","display_name":"DAC",
                  "volume":{"type":"incremental","is_muted":true}}]}
                """.formatted(OUTPUT_ID));
        handler.initialize();

        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_VOLUME));
        assertEquals(OnOffType.ON, states.get(RoonBindingConstants.CHANNEL_MUTE));
    }

    @Test
    public void removalOfTheOutputGoesGone() {
        session.stream("outputs", "Subscribed",
                "{\"outputs\":[{\"output_id\":\"" + OUTPUT_ID + "\",\"zone_id\":\"1601aa\"}]}");
        handler.initialize();

        session.stream("outputs", "Changed", "{\"outputs_removed\":[\"" + OUTPUT_ID + "\"]}");
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.GONE, lastStatus().getStatusDetail());
    }

    @Test
    public void anAbsentOutputIsOfflineUntilTheCoreReportsIt() {
        handler.initialize();
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());

        session.stream("outputs", "Changed",
                "{\"outputs_added\":[{\"output_id\":\"" + OUTPUT_ID + "\",\"zone_id\":\"1601aa\"}]}");
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
    }
}
