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
package org.openhab.binding.roon.internal.discovery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.roon.internal.RoonBindingConstants;
import org.openhab.binding.roon.internal.api.ApiTestSupport;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.thing.ThingUID;

/**
 * Tests for {@link RoonZoneDiscoveryService}'s mapping of mirrored zones and outputs to inbox entries.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonZoneDiscoveryServiceTest {

    private final ThingUID bridgeUID = new ThingUID(RoonBindingConstants.THING_TYPE_CORE, "core");

    @Test
    public void mapsAZoneToAnInboxEntryUnderTheBridge() {
        DiscoveryResult result = RoonZoneDiscoveryService.toZoneResult(bridgeUID,
                ApiTestSupport.zone("{\"zone_id\":\"1601aa\",\"display_name\":\"Bedroom\",\"state\":\"stopped\"}"));

        assertEquals(new ThingUID(RoonBindingConstants.THING_TYPE_ZONE, bridgeUID, "1601aa"), result.getThingUID());
        assertEquals(bridgeUID, result.getBridgeUID());
        assertEquals("1601aa", result.getProperties().get(RoonBindingConstants.CONFIG_ZONE_ID));
        assertEquals(RoonBindingConstants.CONFIG_ZONE_ID, result.getRepresentationProperty());
        assertEquals("Roon Zone \"Bedroom\"", result.getLabel());
    }

    @Test
    public void mapsAnOutputToAnInboxEntryUnderTheBridge() {
        DiscoveryResult result = RoonZoneDiscoveryService.toOutputResult(bridgeUID, ApiTestSupport
                .output("{\"output_id\":\"1701aa\",\"zone_id\":\"1601aa\",\"display_name\":\"Bedroom\"}"));

        assertEquals(new ThingUID(RoonBindingConstants.THING_TYPE_OUTPUT, bridgeUID, "1701aa"), result.getThingUID());
        assertEquals("1701aa", result.getProperties().get(RoonBindingConstants.CONFIG_OUTPUT_ID));
        assertEquals(RoonBindingConstants.CONFIG_OUTPUT_ID, result.getRepresentationProperty());
        assertEquals("Roon Output \"Bedroom\"", result.getLabel());
    }

    @Test
    public void survivesNamelessEntitiesAndHostileIds() {
        // identity is config, so the UID sanitizing must never leak back into the stored id
        DiscoveryResult result = RoonZoneDiscoveryService.toZoneResult(bridgeUID,
                ApiTestSupport.zone("{\"zone_id\":\"weird/id with spaces\"}"));

        assertEquals("weird-id-with-spaces", result.getThingUID().getId());
        assertEquals("weird/id with spaces", result.getProperties().get(RoonBindingConstants.CONFIG_ZONE_ID));
        assertEquals("Roon Zone", result.getLabel());
    }

    @Test
    public void removalTargetsTheSameUidDiscoveryCreated() {
        DiscoveryResult discovered = RoonZoneDiscoveryService.toZoneResult(bridgeUID,
                ApiTestSupport.zone("{\"zone_id\":\"weird/id with spaces\"}"));
        assertEquals(discovered.getThingUID(),
                RoonZoneDiscoveryService.zoneThingUID(bridgeUID, "weird/id with spaces"));
        assertEquals(new ThingUID(RoonBindingConstants.THING_TYPE_OUTPUT, bridgeUID, "1701aa"),
                RoonZoneDiscoveryService.outputThingUID(bridgeUID, "1701aa"));
    }
}
