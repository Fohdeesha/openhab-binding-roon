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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;
import org.openhab.binding.roon.internal.protocol.rpc.RpcTestSupport;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link RoonTransport}: the subscribe wiring, the replace-versus-patch cache semantics of the event
 * families, session replacement, and listener dispatch.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonTransportTest {

    /** Records every listener event as a readable line. */
    private static class RecordingListener implements RoonTransportListener {
        final List<String> events = new ArrayList<>();

        @Override
        public void zoneUpdated(RoonZone zone) {
            events.add("zone:" + zone.getZoneId());
        }

        @Override
        public void zoneSeekChanged(RoonZone zone) {
            events.add("seek:" + zone.getZoneId());
        }

        @Override
        public void zoneRemoved(String zoneId) {
            events.add("zoneRemoved:" + zoneId);
        }

        @Override
        public void outputUpdated(RoonOutput output) {
            events.add("output:" + output.getOutputId());
        }

        @Override
        public void outputRemoved(String outputId) {
            events.add("outputRemoved:" + outputId);
        }

        @Override
        public void cleared() {
            events.add("cleared");
        }
    }

    private final RoonTransport transport = new RoonTransport();
    private final RecordingListener listener = new RecordingListener();
    private final FakeRoonSession session = new FakeRoonSession();

    private FakeRoonSession attached() {
        transport.addListener(listener);
        transport.attach(session);
        return session;
    }

    @Test
    public void attachSubscribesToZonesAndOutputs() {
        attached();
        assertEquals(2, session.subscriptions.size());
        assertEquals("com.roonlabs.transport:2", session.subscriptions.get(0).service());
        assertEquals("zones", session.subscriptions.get(0).name());
        assertEquals("outputs", session.subscriptions.get(1).name());
    }

    @Test
    public void attachingTheSameSessionAgainDoesNotResubscribe() {
        attached();
        // a repeat Registered on the same connection leaves the existing subscriptions streaming
        transport.attach(session);
        assertEquals(2, session.subscriptions.size());
        assertTrue(listener.events.isEmpty());
    }

    @Test
    public void anAlreadyEndedSessionIsNotAttached() {
        // a Registered can still be in delivery while its session already ended on another thread; adopting
        // the spent session could clobber a live one a newer registration attached meanwhile
        attached();
        FakeRoonSession spent = new FakeRoonSession();
        spent.ended = true;

        transport.attach(spent);

        assertTrue(spent.subscriptions.isEmpty(), "an ended session must not be subscribed on");
        // the mirror still serves the live session's streams
        session.stream("zones", "Changed", """
                {"zones_added":[{"zone_id":"1601aa","display_name":"Bedroom","state":"paused"}]}
                """);
        assertNotNull(transport.getZone("1601aa"));
    }

    @Test
    public void subscribedBodySeedsTheCacheAndChangedReplacesWholesale() {
        attached();
        session.stream("zones", "Subscribed", """
                {"zones":[{"zone_id":"1601aa","display_name":"Bedroom","state":"playing",
                  "now_playing":{"three_line":{"line1":"Track","line2":"Artist","line3":"Album"},
                                 "seek_position":10,"length":100}}]}
                """);
        RoonZone playing = transport.getZone("1601aa");
        assertNotNull(playing);
        assertNotNull(playing.getNowPlaying());
        assertEquals(List.of("zone:1601aa"), listener.events);

        // the zone stops: the replacement object has no now_playing, and none may survive in the cache
        session.stream("zones", "Changed",
                "{\"zones_changed\":[{\"zone_id\":\"1601aa\",\"display_name\":\"Bedroom\",\"state\":\"stopped\"}]}");
        RoonZone stopped = transport.getZone("1601aa");
        assertNotNull(stopped);
        assertNull(stopped.getNowPlaying(), "a wholesale replacement must clear vanished fields");
        assertEquals("stopped", stopped.getState());
        assertEquals(List.of("zone:1601aa", "zone:1601aa"), listener.events);
    }

    @Test
    public void seekEventsPatchTheCachedZone() {
        attached();
        session.stream("zones", "Subscribed", """
                {"zones":[{"zone_id":"1601aa","state":"playing","queue_time_remaining":56,
                  "now_playing":{"three_line":{"line1":"Track","line2":"Artist","line3":"Album"},
                                 "seek_position":10,"length":100}}]}
                """);
        session.stream("zones", "Changed",
                "{\"zones_seek_changed\":[{\"zone_id\":\"1601aa\",\"seek_position\":11,\"queue_time_remaining\":55}]}");

        RoonZone zone = transport.getZone("1601aa");
        assertNotNull(zone);
        RoonNowPlaying nowPlaying = zone.getNowPlaying();
        assertNotNull(nowPlaying);
        assertEquals(Long.valueOf(11), nowPlaying.getSeekPositionSeconds());
        assertEquals("Track", nowPlaying.getTitle(), "the patch touches nothing else");
        assertEquals(List.of("zone:1601aa", "seek:1601aa"), listener.events);

        // a seek tick for a zone the mirror does not hold carries nothing worth keeping
        session.stream("zones", "Changed", "{\"zones_seek_changed\":[{\"zone_id\":\"1601zz\",\"seek_position\":1}]}");
        assertNull(transport.getZone("1601zz"));
        assertEquals(2, listener.events.size());
    }

    @Test
    public void removalEventsCarryBareIdsAndEvict() {
        attached();
        session.stream("zones", "Subscribed",
                "{\"zones\":[{\"zone_id\":\"1601aa\",\"state\":\"stopped\"},{\"zone_id\":\"1601bb\",\"state\":\"stopped\"}]}");
        session.stream("zones", "Changed", "{\"zones_removed\":[\"1601aa\",\"1601never\"]}");

        assertNull(transport.getZone("1601aa"));
        assertNotNull(transport.getZone("1601bb"));
        // the never-cached id produces no event; there is no state anyone could be tracking for it
        assertEquals(List.of("zone:1601aa", "zone:1601bb", "zoneRemoved:1601aa"), listener.events);
    }

    @Test
    public void outputEventsFeedTheOutputCache() {
        attached();
        session.stream("outputs", "Subscribed", """
                {"outputs":[{"output_id":"1701aa","zone_id":"1601aa","display_name":"Bedroom",
                  "volume":{"type":"db","min":-80,"max":0,"value":-6,"is_muted":false}}]}
                """);
        RoonOutput output = transport.getOutput("1701aa");
        assertNotNull(output);
        RoonVolume volume = output.getVolume();
        assertNotNull(volume);
        assertEquals(Integer.valueOf(93), volume.asPercent());

        session.stream("outputs", "Changed", """
                {"outputs_changed":[{"output_id":"1701aa","zone_id":"1601aa","display_name":"Bedroom",
                  "volume":{"type":"db","min":-80,"max":0,"value":-40,"is_muted":true}}]}
                """);
        RoonOutput changed = transport.getOutput("1701aa");
        assertNotNull(changed);
        RoonVolume changedVolume = changed.getVolume();
        assertNotNull(changedVolume);
        assertTrue(changedVolume.isMuted());
        assertEquals(Integer.valueOf(50), changedVolume.asPercent());

        session.stream("outputs", "Changed", "{\"outputs_removed\":[\"1701aa\"]}");
        assertNull(transport.getOutput("1701aa"));
        assertEquals(List.of("output:1701aa", "output:1701aa", "outputRemoved:1701aa"), listener.events);
    }

    @Test
    public void unknownEventKeysAndMalformedEntriesAreSkippedNotFatal() {
        attached();
        session.stream("zones", "Changed", """
                {"zones_expanded_someday":[{"zone_id":"1601aa"}],
                 "zones_added":[42, {"display_name":"no id"}, {"zone_id":"1601ok","state":"stopped"}],
                 "zones_removed":"not-an-array"}
                """);
        assertNotNull(transport.getZone("1601ok"), "the good entry lands despite the junk around it");
        assertEquals(List.of("zone:1601ok"), listener.events);
    }

    @Test
    public void detachClearsTheMirrorAndTellsListeners() {
        attached();
        session.stream("zones", "Subscribed", "{\"zones\":[{\"zone_id\":\"1601aa\",\"state\":\"stopped\"}]}");
        transport.detach();

        assertNull(transport.getZone("1601aa"));
        assertTrue(transport.getZones().isEmpty());
        assertEquals(List.of("zone:1601aa", "cleared"), listener.events);

        // detaching again is quiet: there is nothing left to clear
        transport.detach();
        assertEquals(List.of("zone:1601aa", "cleared"), listener.events);
    }

    @Test
    public void aLateEventFromAReplacedSessionIsIgnored() {
        attached();
        session.stream("zones", "Subscribed", "{\"zones\":[{\"zone_id\":\"1601old\",\"state\":\"stopped\"}]}");

        FakeRoonSession replacement = new FakeRoonSession();
        transport.attach(replacement);
        assertEquals(List.of("zone:1601old", "cleared"), listener.events);

        // the old session's stream speaks up late; the mirror must stay untouched
        session.stream("zones", "Changed", "{\"zones_added\":[{\"zone_id\":\"1601stale\",\"state\":\"stopped\"}]}");
        assertNull(transport.getZone("1601stale"));
        assertEquals(List.of("zone:1601old", "cleared"), listener.events);

        replacement.stream("zones", "Subscribed", "{\"zones\":[{\"zone_id\":\"1601new\",\"state\":\"stopped\"}]}");
        assertNotNull(transport.getZone("1601new"));
    }

    @Test
    public void aSubscriptionTheCoreEndsIsLoggedNotFatal() {
        attached();
        session.stream("zones", "Subscribed", "{\"zones\":[{\"zone_id\":\"1601aa\",\"state\":\"paused\"}]}");
        listener.events.clear();

        // live-observed shape for a denied service: a bodyless terminal answer; the mirror keeps what it has
        session.callbackFor("zones")
                .onResponse(RpcTestSupport.response(MooMessage.complete("Unauthorized").requestId(9).build()));
        assertNotNull(transport.getZone("1601aa"));
        assertTrue(transport.isAttached());
        assertTrue(listener.events.isEmpty());
    }

    // commands

    /** Parses the expected wire body; JsonObject equality is member-wise, so key order plays no role. */
    private static JsonObject json(String body) {
        return JsonParser.parseString(body).getAsJsonObject();
    }

    @Test
    public void controlSendsTheDocumentedWireBody() {
        attached();
        transport.control("1601aa", RoonControl.PLAY);

        FakeRoonSession.Requested request = session.onlyRequest();
        assertEquals("com.roonlabs.transport:2", request.service());
        assertEquals("control", request.name());
        assertEquals(json("{\"zone_or_output_id\":\"1601aa\",\"control\":\"play\"}"), request.body());
    }

    @Test
    public void everyControlActionUsesItsWireName() {
        attached();
        // the complete vocabulary of the control endpoint, pinned
        Map<RoonControl, String> wireNames = Map.of(RoonControl.PLAY, "play", RoonControl.PAUSE, "pause",
                RoonControl.STOP, "stop", RoonControl.PREVIOUS, "previous", RoonControl.NEXT, "next");
        assertEquals(wireNames.size(), RoonControl.values().length, "every action must be pinned here");
        for (RoonControl action : RoonControl.values()) {
            session.requests.clear();
            transport.control("1601aa", action);
            assertEquals(json("{\"zone_or_output_id\":\"1601aa\",\"control\":\"" + wireNames.get(action) + "\"}"),
                    session.onlyRequest().body());
        }
    }

    @Test
    public void seekSendsAnAbsolutePosition() {
        attached();
        transport.seek("1601aa", 90);

        FakeRoonSession.Requested request = session.onlyRequest();
        assertEquals("seek", request.name());
        assertEquals(json("{\"zone_or_output_id\":\"1601aa\",\"how\":\"absolute\",\"seconds\":90}"), request.body());
    }

    @Test
    public void seekRelativeSendsASignedOffset() {
        attached();
        transport.seekRelative("1601aa", -10);

        FakeRoonSession.Requested request = session.onlyRequest();
        assertEquals("seek", request.name());
        assertEquals(json("{\"zone_or_output_id\":\"1601aa\",\"how\":\"relative\",\"seconds\":-10}"), request.body());
    }

    @Test
    public void settingsSettersEachSendOnlyTheirField() {
        attached();
        transport.setShuffle("1601aa", true);
        // the endpoint changes exactly the fields present, so a stray field would clobber a setting
        assertEquals(json("{\"zone_or_output_id\":\"1601aa\",\"shuffle\":true}"), session.onlyRequest().body());
        assertEquals("change_settings", session.onlyRequest().name());

        session.requests.clear();
        transport.setLoop("1601aa", "loop_one");
        assertEquals(json("{\"zone_or_output_id\":\"1601aa\",\"loop\":\"loop_one\"}"), session.onlyRequest().body());
        assertEquals("change_settings", session.onlyRequest().name());
    }

    @Test
    public void volumeCommandsSendTheDocumentedWireBodies() {
        attached();
        transport.setVolume("1701aa", Long.valueOf(-40));
        FakeRoonSession.Requested absolute = session.onlyRequest();
        assertEquals("com.roonlabs.transport:2", absolute.service());
        assertEquals("change_volume", absolute.name());
        JsonObject absoluteBody = absolute.body();
        assertNotNull(absoluteBody);
        // an integral native value renders as a JSON integer, the shape the references send
        assertEquals("{\"output_id\":\"1701aa\",\"how\":\"absolute\",\"value\":-40}", absoluteBody.toString());

        session.requests.clear();
        transport.setVolume("1701aa", Double.valueOf(-50.5));
        JsonObject fractionalBody = session.onlyRequest().body();
        assertNotNull(fractionalBody);
        assertEquals("{\"output_id\":\"1701aa\",\"how\":\"absolute\",\"value\":-50.5}", fractionalBody.toString());

        session.requests.clear();
        transport.stepVolume("1701aa", -1);
        FakeRoonSession.Requested step = session.onlyRequest();
        assertEquals("change_volume", step.name());
        assertEquals(json("{\"output_id\":\"1701aa\",\"how\":\"relative_step\",\"value\":-1}"), step.body());

        session.requests.clear();
        transport.setMute("1701aa", true);
        FakeRoonSession.Requested mute = session.onlyRequest();
        assertEquals("mute", mute.name());
        assertEquals(json("{\"output_id\":\"1701aa\",\"how\":\"mute\"}"), mute.body());

        session.requests.clear();
        transport.setMute("1701aa", false);
        assertEquals(json("{\"output_id\":\"1701aa\",\"how\":\"unmute\"}"), session.onlyRequest().body());
    }

    @Test
    public void commandsWithoutASessionAreDropped() {
        transport.control("1601aa", RoonControl.PLAY);
        transport.seek("1601aa", 5);
        transport.setShuffle("1601aa", true);
        transport.setVolume("1701aa", -40);
        transport.stepVolume("1701aa", 1);
        transport.setMute("1701aa", true);
        assertTrue(session.requests.isEmpty());

        attached();
        transport.detach();
        transport.control("1601aa", RoonControl.PLAY);
        assertTrue(session.requests.isEmpty());
    }

    @Test
    public void commandResponsesOfEveryKindAreContained() {
        attached();
        transport.control("1601aa", RoonControl.PLAY);
        // the granted case answers a bodyless COMPLETE Success; refusals differ only in the name
        session.answer(session.onlyRequest(), "Success");

        session.requests.clear();
        transport.control("1601aa", RoonControl.NEXT);
        session.answer(session.onlyRequest(), "InvalidRequest");

        session.requests.clear();
        transport.seek("1601aa", 5);
        session.onlyRequest().callback().onConnectionLost();
    }

    @Test
    public void aFailingSendIsContainedAndCommandsContinue() {
        attached();
        session.failRequests = true;
        transport.control("1601aa", RoonControl.PLAY);

        session.failRequests = false;
        transport.control("1601aa", RoonControl.PAUSE);
        assertEquals(1, session.requests.size());
    }

    // image fetches

    /** Records the one outcome of a fetch as a readable line. */
    private static class RecordingImageCallback implements RoonImageCallback {
        final List<String> outcomes = new ArrayList<>();

        @Override
        public void onImage(byte[] bytes, String contentType) {
            outcomes.add("image:" + bytes.length + ":" + contentType);
        }

        @Override
        public void onRefused(String reason) {
            outcomes.add("refused:" + reason);
        }

        @Override
        public void onUnavailable() {
            outcomes.add("unavailable");
        }
    }

    private final RecordingImageCallback imageCallback = new RecordingImageCallback();

    @Test
    public void fetchImageSendsTheDocumentedWireBody() {
        attached();
        transport.fetchImage("abcd1234", 500, imageCallback);

        FakeRoonSession.Requested request = session.onlyRequest();
        assertEquals("com.roonlabs.image:1", request.service());
        assertEquals("get_image", request.name());
        // width and height are mandatory once scale is set; fit preserves the aspect ratio
        assertEquals(json("{\"image_key\":\"abcd1234\",\"scale\":\"fit\",\"width\":500,\"height\":500}"),
                request.body());
        assertTrue(imageCallback.outcomes.isEmpty(), "no outcome before the core answers");
    }

    @Test
    public void aServedImageArrivesWithItsBytesAndContentType() {
        attached();
        transport.fetchImage("abcd1234", 500, imageCallback);

        byte[] jpeg = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 42 };
        session.onlyRequest().callback().onResponse(
                RpcTestSupport.response(MooMessage.complete("Success").requestId(9).body(jpeg, "image/jpeg").build()));
        assertEquals(List.of("image:5:image/jpeg"), imageCallback.outcomes);
    }

    @Test
    public void anUnexpectedContinueIsHeldOutForTheComplete() {
        attached();
        transport.fetchImage("abcd1234", 500, imageCallback);

        FakeRoonSession.Requested request = session.onlyRequest();
        request.callback()
                .onResponse(RpcTestSupport.response(MooMessage.continuation("Progress").requestId(9).build()));
        assertTrue(imageCallback.outcomes.isEmpty(), "a CONTINUE is not the image");

        byte[] png = { (byte) 0x89, 'P', 'N', 'G', 13 };
        request.callback().onResponse(
                RpcTestSupport.response(MooMessage.complete("Success").requestId(9).body(png, "image/png").build()));
        assertEquals(List.of("image:5:image/png"), imageCallback.outcomes);
    }

    @Test
    public void aRefusedImageFetchReportsTheResponseName() {
        attached();
        transport.fetchImage("bogus", 500, imageCallback);
        session.answer(session.onlyRequest(), "InvalidRequest");
        assertEquals(List.of("refused:InvalidRequest"), imageCallback.outcomes);
    }

    @Test
    public void aRefusalWithAMessageBodyCarriesTheDetail() {
        attached();
        transport.fetchImage("abcd1234", 500, imageCallback);
        // live-observed: the image service, unlike the transport, explains some errors in a JSON body
        session.onlyRequest().callback().onResponse(RpcTestSupport.response(MooMessage.complete("InvalidRequest")
                .requestId(9).jsonBody("{\"message\":\"JSON: missing required int field: width\"}").build()));
        assertEquals(List.of("refused:InvalidRequest (JSON: missing required int field: width)"),
                imageCallback.outcomes);
    }

    @Test
    public void aSuccessWithoutBytesIsARefusal() {
        attached();
        transport.fetchImage("abcd1234", 500, imageCallback);
        // never observed live, but a bodyless Success carries nothing a caller could render
        session.answer(session.onlyRequest(), "Success");
        assertEquals(List.of("refused:Success without image data"), imageCallback.outcomes);
    }

    @Test
    public void fetchImageWithoutAConnectionIsUnavailable() {
        transport.fetchImage("abcd1234", 500, imageCallback);
        assertEquals(List.of("unavailable"), imageCallback.outcomes);
        assertTrue(session.requests.isEmpty());

        attached();
        session.failRequests = true;
        transport.fetchImage("abcd1234", 500, imageCallback);
        assertEquals(List.of("unavailable", "unavailable"), imageCallback.outcomes);

        session.failRequests = false;
        transport.fetchImage("abcd1234", 500, imageCallback);
        session.onlyRequest().callback().onConnectionLost();
        assertEquals(List.of("unavailable", "unavailable", "unavailable"), imageCallback.outcomes);
    }

    @Test
    public void aFailingListenerDoesNotStopDispatch() {
        RoonTransport transport = new RoonTransport();
        RecordingListener second = new RecordingListener();
        transport.addListener(new RoonTransportListener() {
            @Override
            public void zoneUpdated(RoonZone zone) {
                throw new IllegalStateException("broken listener (test)");
            }

            @Override
            public void zoneSeekChanged(RoonZone zone) {
            }

            @Override
            public void zoneRemoved(String zoneId) {
            }

            @Override
            public void outputUpdated(RoonOutput output) {
            }

            @Override
            public void outputRemoved(String outputId) {
            }

            @Override
            public void cleared() {
            }
        });
        transport.addListener(second);
        FakeRoonSession session = new FakeRoonSession();
        transport.attach(session);

        session.stream("zones", "Subscribed", "{\"zones\":[{\"zone_id\":\"1601aa\",\"state\":\"stopped\"}]}");
        assertEquals(List.of("zone:1601aa"), second.events);
    }
}
