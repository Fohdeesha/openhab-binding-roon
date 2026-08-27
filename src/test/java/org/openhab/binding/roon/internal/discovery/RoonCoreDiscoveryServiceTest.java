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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.openhab.binding.roon.internal.RoonBindingConstants.CONFIG_UNIQUE_ID;
import static org.openhab.binding.roon.internal.RoonBindingConstants.PROPERTY_DISPLAY_NAME;
import static org.openhab.binding.roon.internal.RoonBindingConstants.PROPERTY_DISPLAY_VERSION;
import static org.openhab.binding.roon.internal.RoonBindingConstants.PROPERTY_LAST_SEEN_ADDRESS;
import static org.openhab.binding.roon.internal.RoonBindingConstants.THING_TYPE_CORE;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.roon.internal.protocol.sood.DiscoveredCore;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.thing.ThingUID;

/**
 * Tests for {@link RoonCoreDiscoveryService}'s mapping of discovered cores to inbox entries.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonCoreDiscoveryServiceTest {

    @Test
    public void mapsCoreToInboxEntry() {
        DiscoveredCore core = new DiscoveredCore("1b2d3f40-5566-7788-99aa-bbccddeeff00", "192.168.1.25", 9330,
                "Living Room", "2.71 (build 1683) production");
        DiscoveryResult result = RoonCoreDiscoveryService.toDiscoveryResult(core);
        assertEquals(new ThingUID(THING_TYPE_CORE, "1b2d3f40-5566-7788-99aa-bbccddeeff00"), result.getThingUID());
        assertEquals(THING_TYPE_CORE, result.getThingTypeUID());
        assertEquals(CONFIG_UNIQUE_ID, result.getRepresentationProperty());
        assertEquals("1b2d3f40-5566-7788-99aa-bbccddeeff00", result.getProperties().get(CONFIG_UNIQUE_ID));
        assertEquals("192.168.1.25:9330", result.getProperties().get(PROPERTY_LAST_SEEN_ADDRESS));
        assertEquals("Living Room", result.getProperties().get(PROPERTY_DISPLAY_NAME));
        assertEquals("2.71 (build 1683) production", result.getProperties().get(PROPERTY_DISPLAY_VERSION));
        assertEquals("Roon Core \"Living Room\"", result.getLabel());
    }

    @Test
    public void survivesMinimalCoreAndHostileUniqueId() {
        // identity is config, so the UID sanitizing must never leak back into the stored unique id
        DiscoveredCore core = new DiscoveredCore("weird/id with spaces", "10.0.0.7", 80, null, null);
        DiscoveryResult result = RoonCoreDiscoveryService.toDiscoveryResult(core);
        assertEquals("weird-id-with-spaces", result.getThingUID().getId());
        assertEquals("weird/id with spaces", result.getProperties().get(CONFIG_UNIQUE_ID));
        assertEquals("10.0.0.7:80", result.getProperties().get(PROPERTY_LAST_SEEN_ADDRESS));
        assertEquals("Roon Core", result.getLabel());
        assertFalse(result.getProperties().containsKey(PROPERTY_DISPLAY_NAME));
        assertFalse(result.getProperties().containsKey(PROPERTY_DISPLAY_VERSION));
    }
}
