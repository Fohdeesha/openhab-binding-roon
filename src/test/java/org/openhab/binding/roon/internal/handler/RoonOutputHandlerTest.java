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
import org.openhab.binding.roon.internal.api.ApiTestSupport;
import org.openhab.binding.roon.internal.api.FakeRoonSession;
import org.openhab.binding.roon.internal.api.RoonTransport;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.IncreaseDecreaseType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.StringType;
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
 * Tests for {@link RoonOutputHandler}: the mapping of mirrored output state onto the volume and mute channels
 * across the volume scales the devices use, and of channel commands onto the volume and mute endpoints.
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
    public void underABridgeThatIsNotOnlineTheAbsentOutputIsTheBridgesDoing() {
        when(bridge.getStatus()).thenReturn(ThingStatus.OFFLINE);
        handler.initialize();
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());
    }

    @Test
    public void aLateOutputEventCannotOutliveTheConnection() {
        session.stream("outputs", "Subscribed", "{\"outputs\":[{\"output_id\":\"" + OUTPUT_ID + "\"}]}");
        handler.initialize();
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        transport.detach();
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());
        states.clear();

        handler.outputUpdated(ApiTestSupport.output("{\"output_id\":\"" + OUTPUT_ID + "\"}"));
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());
        assertTrue(states.isEmpty());
    }

    @Test
    public void anAbsentOutputIsOfflineUntilTheCoreReportsIt() {
        handler.initialize();
        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.GONE, lastStatus().getStatusDetail());

        session.stream("outputs", "Changed",
                "{\"outputs_added\":[{\"output_id\":\"" + OUTPUT_ID + "\",\"zone_id\":\"1601aa\"}]}");
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
    }

    // commands

    /** Streams the live core's db-scaled output shape: -80..0 in whole-number steps, at -6 dB unmuted. */
    private void streamDbOutput() {
        session.stream("outputs", "Subscribed", """
                {"outputs":[{"output_id":"%s","zone_id":"1601aa","display_name":"Bedroom",
                  "volume":{"type":"db","min":-80,"max":0,"value":-6,"step":1,"is_muted":false}}]}
                """.formatted(OUTPUT_ID));
    }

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
    public void percentCommandsScaleToTheOutputsNativeVolume() {
        streamDbOutput();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_VOLUME, new PercentType(25));
        assertOnlyRequest("change_volume", "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"absolute\",\"value\":-60}");

        command(RoonBindingConstants.CHANNEL_VOLUME, PercentType.HUNDRED);
        assertOnlyRequest("change_volume", "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"absolute\",\"value\":0}");
    }

    @Test
    public void increaseAndDecreaseMoveOneDeviceStep() {
        streamDbOutput();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_VOLUME, IncreaseDecreaseType.INCREASE);
        assertOnlyRequest("change_volume",
                "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"relative_step\",\"value\":1}");

        command(RoonBindingConstants.CHANNEL_VOLUME, IncreaseDecreaseType.DECREASE);
        assertOnlyRequest("change_volume",
                "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"relative_step\",\"value\":-1}");
    }

    @Test
    public void onOffOnTheVolumeChannelMapsToMuteAndRestoresTheShownLevel() {
        streamDbOutput();
        handler.initialize();

        states.clear();
        command(RoonBindingConstants.CHANNEL_VOLUME, OnOffType.OFF);
        assertOnlyRequest("mute", "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"mute\"}");
        // the framework has optimistically shown 0%; the handler puts the real level back
        assertEquals(new PercentType(93), states.get(RoonBindingConstants.CHANNEL_VOLUME));

        states.clear();
        command(RoonBindingConstants.CHANNEL_VOLUME, OnOffType.ON);
        assertOnlyRequest("mute", "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"unmute\"}");
        assertEquals(new PercentType(93), states.get(RoonBindingConstants.CHANNEL_VOLUME));
    }

    @Test
    public void muteChannelCommandsMapToTheWireVerbs() {
        streamDbOutput();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_MUTE, OnOffType.ON);
        assertOnlyRequest("mute", "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"mute\"}");

        command(RoonBindingConstants.CHANNEL_MUTE, OnOffType.OFF);
        assertOnlyRequest("mute", "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"unmute\"}");
    }

    @Test
    public void percentOnAnOutputWithoutAScaleIsRefusedAndTheTruthRerendered() {
        // a fixed-volume output carries no volume object at all
        session.stream("outputs", "Subscribed",
                "{\"outputs\":[{\"output_id\":\"" + OUTPUT_ID + "\",\"zone_id\":\"1601aa\",\"display_name\":\"TV\"}]}");
        handler.initialize();

        states.clear();
        command(RoonBindingConstants.CHANNEL_VOLUME, new PercentType(50));
        assertTrue(session.requests.isEmpty(), "there is no scale to compute a native value on");
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_VOLUME),
                "the optimistic percent must be replaced by the true state");

        // an incremental control has a volume object but no absolute scale
        session.stream("outputs", "Changed", """
                {"outputs_changed":[{"output_id":"%s","zone_id":"1601aa","display_name":"DAC",
                  "volume":{"type":"incremental","is_muted":false}}]}
                """.formatted(OUTPUT_ID));
        states.clear();
        command(RoonBindingConstants.CHANNEL_VOLUME, new PercentType(50));
        assertTrue(session.requests.isEmpty());
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_VOLUME));
    }

    @Test
    public void muteOnAVolumelessOutputIsSentButTheTruthRerendered() {
        session.stream("outputs", "Subscribed",
                "{\"outputs\":[{\"output_id\":\"" + OUTPUT_ID + "\",\"zone_id\":\"1601aa\",\"display_name\":\"TV\"}]}");
        handler.initialize();

        states.clear();
        command(RoonBindingConstants.CHANNEL_MUTE, OnOffType.ON);
        // still sent — the core is the authority; live-observed, it answers Success yet ignores it
        assertOnlyRequest("mute", "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"mute\"}");
        // no event will ever correct the framework's optimistic ON, so the handler must
        assertEquals(UnDefType.UNDEF, states.get(RoonBindingConstants.CHANNEL_MUTE));
    }

    @Test
    public void anIncrementalOutputStillStepsAndMutes() {
        session.stream("outputs", "Subscribed", """
                {"outputs":[{"output_id":"%s","zone_id":"1601aa","display_name":"DAC",
                  "volume":{"type":"incremental","is_muted":false}}]}
                """.formatted(OUTPUT_ID));
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_VOLUME, IncreaseDecreaseType.INCREASE);
        assertOnlyRequest("change_volume",
                "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"relative_step\",\"value\":1}");

        command(RoonBindingConstants.CHANNEL_MUTE, OnOffType.ON);
        assertOnlyRequest("mute", "{\"output_id\":\"" + OUTPUT_ID + "\",\"how\":\"mute\"}");
    }

    @Test
    public void refreshRerendersWithoutSendingAnything() {
        streamDbOutput();
        handler.initialize();
        states.clear();

        command(RoonBindingConstants.CHANNEL_VOLUME, RefreshType.REFRESH);
        assertEquals(new PercentType(93), states.get(RoonBindingConstants.CHANNEL_VOLUME));
        assertTrue(session.requests.isEmpty());
    }

    @Test
    public void commandsWithoutABridgeAreDropped() {
        when(callback.getBridge(bridgeUID)).thenReturn(null);
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_VOLUME, new PercentType(10));
        command(RoonBindingConstants.CHANNEL_MUTE, OnOffType.ON);
        assertTrue(session.requests.isEmpty());
    }

    @Test
    public void unsupportedCommandTypesAreIgnored() {
        streamDbOutput();
        handler.initialize();

        command(RoonBindingConstants.CHANNEL_VOLUME, new StringType("loud"));
        command(RoonBindingConstants.CHANNEL_MUTE, new PercentType(50));
        command("no-such-channel", OnOffType.ON);
        assertTrue(session.requests.isEmpty());
    }
}
