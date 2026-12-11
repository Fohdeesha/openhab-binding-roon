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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.openhab.binding.roon.internal.RoonBindingConstants.CONFIG_UNIQUE_ID;
import static org.openhab.binding.roon.internal.RoonBindingConstants.PROPERTY_DISPLAY_NAME;
import static org.openhab.binding.roon.internal.RoonBindingConstants.PROPERTY_DISPLAY_VERSION;
import static org.openhab.binding.roon.internal.RoonBindingConstants.PROPERTY_LAST_SEEN_ADDRESS;
import static org.openhab.binding.roon.internal.RoonBindingConstants.THING_TYPE_CORE;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.roon.internal.protocol.sood.DiscoveredCore;
import org.openhab.binding.roon.internal.protocol.sood.SoodDiscoveryClient;
import org.openhab.core.config.discovery.DiscoveryListener;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.thing.ThingUID;

/**
 * Tests for {@link RoonCoreDiscoveryService}: the mapping of discovered cores to inbox entries, and how scans
 * run — with a scripted client standing in for the network.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonCoreDiscoveryServiceTest {

    private static final DiscoveredCore CORE = new DiscoveredCore("1b2d3f40-5566-7788-99aa-bbccddeeff00",
            "192.168.1.25", 9330, "Living Room", "2.71 (build 1683) production");

    /** A sweep that stays open until the test releases it, then reports one core. */
    private static class HeldSweepClient extends SoodDiscoveryClient {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void sweep(Duration duration, CoreListener listener) throws IOException {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted (test)");
            }
            listener.coreDiscovered(CORE);
        }
    }

    @Test
    public void aScanReturnsAtOnceAndReportsWhatItsSweepFinds() throws Exception {
        HeldSweepClient client = new HeldSweepClient();
        RoonCoreDiscoveryService service = new RoonCoreDiscoveryService(client);
        BlockingQueue<DiscoveryResult> results = new LinkedBlockingQueue<>();
        DiscoveryListener listener = mock(DiscoveryListener.class);
        doAnswer(invocation -> {
            results.add(invocation.getArgument(1));
            return null;
        }).when(listener).thingDiscovered(any(), any(DiscoveryResult.class));
        service.addDiscoveryListener(listener);

        // the sweep is held open, so a scan running it on the calling thread could not return
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> service.startScan());
        assertTrue(client.started.await(10, TimeUnit.SECONDS), "expected the sweep to run in the background");

        client.release.countDown();
        DiscoveryResult result = results.poll(10, TimeUnit.SECONDS);
        assertNotNull(result);
        assertEquals(new ThingUID(THING_TYPE_CORE, CORE.uniqueId()), result.getThingUID());
    }

    @Test
    public void aSweepThatFailsInAnyWayIsContained() {
        RoonCoreDiscoveryService broken = new RoonCoreDiscoveryService(new SoodDiscoveryClient() {
            @Override
            public void sweep(Duration duration, CoreListener listener) {
                throw new IllegalStateException("broken (test)");
            }
        });
        RoonCoreDiscoveryService offline = new RoonCoreDiscoveryService(new SoodDiscoveryClient() {
            @Override
            public void sweep(Duration duration, CoreListener listener) throws IOException {
                throw new IOException("no interface (test)");
            }
        });
        // the background job runs exactly this, and a single escaping exception would cancel it for good
        assertDoesNotThrow(() -> broken.sweep());
        assertDoesNotThrow(() -> offline.sweep());
    }

    @Test
    public void mapsCoreToInboxEntry() {
        DiscoveryResult result = RoonCoreDiscoveryService.toDiscoveryResult(CORE);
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
