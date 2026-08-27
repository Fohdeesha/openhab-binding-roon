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
package org.openhab.binding.roon.internal.protocol.sood;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link SoodDiscoveryClient}'s datagram filtering — the pure part of discovery. The listener sees
 * exactly the datagrams a real port-9003 neighbourhood produces: core responses, other extensions' queries,
 * and junk; everything but a well-formed core response must be dropped without a trace.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class SoodDiscoveryClientTest {

    private static final String SOURCE = "192.168.1.25";
    private static final String UNIQUE_ID = "1b2d3f40-5566-7788-99aa-bbccddeeff00";

    @Test
    public void fullResponseAsObservedLive() {
        SoodMessage response = SoodMessage.response() //
                .property(SoodProtocol.PROP_NAME, "Living Room") //
                .property(SoodProtocol.PROP_DISPLAY_VERSION, "2.71 (build 1683) production") //
                .property(SoodProtocol.PROP_UNIQUE_ID, UNIQUE_ID) //
                .property(SoodProtocol.PROP_SERVICE_ID, SoodProtocol.CORE_SERVICE_ID) //
                .property("tcp_port", "9150") //
                .property(SoodProtocol.PROP_HTTP_PORT, "9330") //
                .property("https_port", "45091") //
                .property(SoodProtocol.PROP_TID, "00000000-0000-0000-0000-000000000000") //
                .build();
        DiscoveredCore core = parse(response);
        assertNotNull(core);
        assertEquals(UNIQUE_ID, core.getUniqueId());
        assertEquals(SOURCE, core.getHost());
        assertEquals(9330, core.getHttpPort());
        assertEquals("Living Room", core.getDisplayName());
        assertEquals("2.71 (build 1683) production", core.getDisplayVersion());
    }

    @Test
    public void minimalResponseIsEnough() {
        DiscoveredCore core = parse(minimalResponse().build());
        assertNotNull(core);
        assertEquals(UNIQUE_ID, core.getUniqueId());
        assertEquals(SOURCE, core.getHost());
        assertEquals(9330, core.getHttpPort());
        assertNull(core.getDisplayName());
        assertNull(core.getDisplayVersion());
    }

    @Test
    public void queriesAreDropped() {
        // the receive path never sees our own looped-back multicast, but other extensions do query
        SoodMessage query = SoodMessage.query() //
                .property(SoodProtocol.PROP_QUERY_SERVICE_ID, SoodProtocol.CORE_SERVICE_ID) //
                .property(SoodProtocol.PROP_TID, "5f34e2b1-77c8-4b6f-9a01-3d6a8be2c410") //
                .build();
        assertNull(parse(query));
    }

    @Test
    public void otherServicesAndMissingServiceIdAreDropped() {
        assertNull(parse(minimalResponse() //
                .property(SoodProtocol.PROP_SERVICE_ID, "ffffffff-0000-0000-0000-000000000000").build()));
        assertNull(parse(SoodMessage.response() //
                .property(SoodProtocol.PROP_UNIQUE_ID, UNIQUE_ID) //
                .property(SoodProtocol.PROP_HTTP_PORT, "9330") //
                .build()));
    }

    @Test
    public void unusableUniqueIdIsDropped() {
        assertNull(parse(SoodMessage.response() //
                .property(SoodProtocol.PROP_SERVICE_ID, SoodProtocol.CORE_SERVICE_ID) //
                .property(SoodProtocol.PROP_HTTP_PORT, "9330") //
                .build()));
        assertNull(parse(minimalResponse().property(SoodProtocol.PROP_UNIQUE_ID, "").build()));
        assertNull(parse(minimalResponse().property(SoodProtocol.PROP_UNIQUE_ID, null).build()));
    }

    @Test
    public void unusableHttpPortIsDropped() {
        assertNull(parse(SoodMessage.response() //
                .property(SoodProtocol.PROP_SERVICE_ID, SoodProtocol.CORE_SERVICE_ID) //
                .property(SoodProtocol.PROP_UNIQUE_ID, UNIQUE_ID) //
                .build()));
        assertNull(parse(minimalResponse().property(SoodProtocol.PROP_HTTP_PORT, "no").build()));
        assertNull(parse(minimalResponse().property(SoodProtocol.PROP_HTTP_PORT, "").build()));
        assertNull(parse(minimalResponse().property(SoodProtocol.PROP_HTTP_PORT, null).build()));
        assertNull(parse(minimalResponse().property(SoodProtocol.PROP_HTTP_PORT, "0").build()));
        assertNull(parse(minimalResponse().property(SoodProtocol.PROP_HTTP_PORT, "65536").build()));
    }

    @Test
    public void replyAddressOverridesTheSource() {
        DiscoveredCore overridden = parse(minimalResponse() //
                .property(SoodProtocol.PROP_REPLY_ADDRESS, "10.0.0.7") //
                .property(SoodProtocol.PROP_REPLY_PORT, "9003") //
                .build());
        assertNotNull(overridden);
        assertEquals("10.0.0.7", overridden.getHost());

        // a null-valued _replyaddr is "no override"; an empty one is junk and drops the datagram
        DiscoveredCore nullOverride = parse(minimalResponse().property(SoodProtocol.PROP_REPLY_ADDRESS, null).build());
        assertNotNull(nullOverride);
        assertEquals(SOURCE, nullOverride.getHost());
        assertNull(parse(minimalResponse().property(SoodProtocol.PROP_REPLY_ADDRESS, "").build()));
    }

    @Test
    public void undecodableDatagramsAreDropped() {
        assertNull(SoodDiscoveryClient.parseResponse(new byte[0], SOURCE));
        assertNull(SoodDiscoveryClient.parseResponse("junk".getBytes(StandardCharsets.US_ASCII), SOURCE));
        byte[] truncated = SoodCodec.encode(minimalResponse().build());
        assertNull(SoodDiscoveryClient.parseResponse(Arrays.copyOf(truncated, truncated.length - 1), SOURCE));
    }

    private static SoodMessage.Builder minimalResponse() {
        return SoodMessage.response() //
                .property(SoodProtocol.PROP_SERVICE_ID, SoodProtocol.CORE_SERVICE_ID) //
                .property(SoodProtocol.PROP_UNIQUE_ID, UNIQUE_ID) //
                .property(SoodProtocol.PROP_HTTP_PORT, "9330");
    }

    private static @Nullable DiscoveredCore parse(SoodMessage message) {
        return SoodDiscoveryClient.parseResponse(SoodCodec.encode(message), SOURCE);
    }
}
