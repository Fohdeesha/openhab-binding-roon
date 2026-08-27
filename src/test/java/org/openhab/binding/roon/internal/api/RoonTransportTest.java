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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;
import org.openhab.binding.roon.internal.protocol.rpc.RpcTestSupport;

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
        assertEquals(Long.valueOf(55), zone.getQueueTimeRemainingSeconds());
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
    public void aRefusedSubscriptionIsLoggedNotFatal() {
        attached();
        // live-observed shape for a denied service: a bodyless terminal answer
        session.callbackFor("zones")
                .onResponse(RpcTestSupport.response(MooMessage.complete("Unauthorized").requestId(9).build()));
        assertTrue(transport.getZones().isEmpty());
        assertTrue(listener.events.isEmpty());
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
