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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link SoodDiscoveryClient}. The datagram filtering is pure: the listener sees exactly the
 * datagrams a real port-9003 neighbourhood produces — core responses, other extensions' queries, and junk —
 * and everything but a well-formed core response must be dropped without a trace. The sweep loop is driven
 * over loopback sockets, with a socket of the test's playing the core, so nothing here reaches a real network.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class SoodDiscoveryClientTest {

    private static final String SOURCE = "192.168.1.25";
    private static final String UNIQUE_ID = "1b2d3f40-5566-7788-99aa-bbccddeeff00";
    private static final String OTHER_UNIQUE_ID = "99999999-5566-7788-99aa-bbccddeeff00";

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
        assertEquals(UNIQUE_ID, core.uniqueId());
        assertEquals(SOURCE, core.host());
        assertEquals(9330, core.httpPort());
        assertEquals("Living Room", core.displayName());
        assertEquals("2.71 (build 1683) production", core.displayVersion());
    }

    @Test
    public void minimalResponseIsEnough() {
        DiscoveredCore core = parse(minimalResponse().build());
        assertNotNull(core);
        assertEquals(UNIQUE_ID, core.uniqueId());
        assertEquals(SOURCE, core.host());
        assertEquals(9330, core.httpPort());
        assertNull(core.displayName());
        assertNull(core.displayVersion());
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
        assertEquals("10.0.0.7", overridden.host());

        // a null-valued _replyaddr is "no override"; an empty one is junk and drops the datagram
        DiscoveredCore nullOverride = parse(minimalResponse().property(SoodProtocol.PROP_REPLY_ADDRESS, null).build());
        assertNotNull(nullOverride);
        assertEquals(SOURCE, nullOverride.host());
        assertNull(parse(minimalResponse().property(SoodProtocol.PROP_REPLY_ADDRESS, "").build()));
    }

    @Test
    public void undecodableDatagramsAreDropped() {
        assertNull(SoodDiscoveryClient.parseResponse(new byte[0], SOURCE));
        assertNull(SoodDiscoveryClient.parseResponse("junk".getBytes(StandardCharsets.US_ASCII), SOURCE));
        byte[] truncated = SoodCodec.encode(minimalResponse().build());
        assertNull(SoodDiscoveryClient.parseResponse(Arrays.copyOf(truncated, truncated.length - 1), SOURCE));
    }

    // the sweep loop, over loopback

    /** One discovery socket in a selector and a socket playing the core, both bound to the loopback address. */
    private static final class Loopback implements AutoCloseable {
        private final Selector selector = Selector.open();
        private final DatagramChannel client = DatagramChannel.open(StandardProtocolFamily.INET);
        private final DatagramChannel core = DatagramChannel.open(StandardProtocolFamily.INET);
        private final InetSocketAddress clientAddress;
        private final InetSocketAddress coreAddress;

        Loopback() throws IOException {
            InetAddress loopback = InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 });
            client.bind(new InetSocketAddress(loopback, 0));
            client.configureBlocking(false);
            client.register(selector, SelectionKey.OP_READ);
            core.bind(new InetSocketAddress(loopback, 0));
            core.configureBlocking(false);
            clientAddress = (InetSocketAddress) Objects.requireNonNull(client.getLocalAddress());
            coreAddress = (InetSocketAddress) Objects.requireNonNull(core.getLocalAddress());
        }

        /** Queues a datagram from the core for the sweep to find. */
        void coreSends(byte[] datagram) throws IOException {
            core.send(ByteBuffer.wrap(datagram), clientAddress);
        }

        /** Floods the discovery socket with junk from several threads until the returned switch is turned off. */
        AtomicBoolean flood(int threads) {
            AtomicBoolean running = new AtomicBoolean(true);
            for (int i = 0; i < threads; i++) {
                Thread flooder = new Thread(() -> {
                    try (DatagramChannel channel = DatagramChannel.open(StandardProtocolFamily.INET)) {
                        ByteBuffer junk = ByteBuffer.wrap("junk".getBytes(StandardCharsets.US_ASCII));
                        while (running.get()) {
                            junk.rewind();
                            channel.send(junk, clientAddress);
                        }
                    } catch (IOException e) {
                        // the test is over
                    }
                });
                flooder.setDaemon(true);
                flooder.start();
            }
            return running;
        }

        /** Runs a sweep whose queries go to the core socket in place of the multicast group. */
        void sweep(Duration duration, SoodDiscoveryClient.CoreListener listener) throws IOException {
            new SoodDiscoveryClient().run(selector, List.of(new SoodDiscoveryClient.Sender(client, null)), coreAddress,
                    duration, listener);
        }

        /** Waits for the given number of queries to reach the core socket and decodes them. */
        List<SoodMessage> awaitQueries(int count) throws Exception {
            List<SoodMessage> queries = new ArrayList<>();
            ByteBuffer buffer = ByteBuffer.allocate(2048);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (queries.size() < count && System.nanoTime() < deadline) {
                buffer.clear();
                if (core.receive(buffer) == null) {
                    Thread.sleep(5);
                    continue;
                }
                buffer.flip();
                byte[] datagram = new byte[buffer.remaining()];
                buffer.get(datagram);
                queries.add(SoodCodec.decode(datagram));
            }
            return queries;
        }

        @Override
        public void close() throws IOException {
            selector.close();
            client.close();
            core.close();
        }
    }

    @Test
    public void aSweepQueriesInTwoVolleysAndReportsEachCoreOnce() throws Exception {
        try (Loopback net = new Loopback()) {
            // the core answering twice (as observed live), a second core, and junk in between
            net.coreSends(SoodCodec.encode(minimalResponse().build()));
            net.coreSends("junk".getBytes(StandardCharsets.US_ASCII));
            net.coreSends(SoodCodec.encode(minimalResponse().build()));
            net.coreSends(
                    SoodCodec.encode(minimalResponse().property(SoodProtocol.PROP_UNIQUE_ID, OTHER_UNIQUE_ID).build()));

            List<DiscoveredCore> found = new ArrayList<>();
            net.sweep(Duration.ofMillis(400), core -> {
                found.add(core);
                return true;
            });

            assertEquals(2, found.size());
            assertEquals(UNIQUE_ID, found.get(0).uniqueId());
            assertEquals("127.0.0.1", found.get(0).host());
            assertEquals(9330, found.get(0).httpPort());
            assertEquals(OTHER_UNIQUE_ID, found.get(1).uniqueId());

            // both volleys went out, each a well-formed query for the core service under the sweep's one id
            List<SoodMessage> queries = net.awaitQueries(2);
            assertEquals(2, queries.size());
            for (SoodMessage query : queries) {
                assertTrue(query.isQuery());
                assertEquals(SoodProtocol.CORE_SERVICE_ID, query.getProperty(SoodProtocol.PROP_QUERY_SERVICE_ID));
            }
            assertNotNull(queries.get(0).getProperty(SoodProtocol.PROP_TID));
            assertEquals(queries.get(0), queries.get(1));
        }
    }

    @Test
    public void aListenerCanEndTheSweepEarly() throws Exception {
        try (Loopback net = new Loopback()) {
            net.coreSends(SoodCodec.encode(minimalResponse().build()));
            net.coreSends(
                    SoodCodec.encode(minimalResponse().property(SoodProtocol.PROP_UNIQUE_ID, OTHER_UNIQUE_ID).build()));

            List<String> found = new ArrayList<>();
            long start = System.nanoTime();
            net.sweep(Duration.ofSeconds(30), core -> {
                found.add(core.uniqueId());
                return false;
            });

            // at the listener's word, not after the batch at hand and certainly not at the deadline
            assertEquals(List.of(UNIQUE_ID), found);
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10));
        }
    }

    @Test
    public void aFloodCannotHoldTheSweepPastItsDeadline() throws Exception {
        try (Loopback net = new Loopback()) {
            // any host on the LAN can see the query's source port and send faster than the sweep reads
            AtomicBoolean flooding = net.flood(4);
            try {
                // a sweep held by the flood never returns at all; fail after a generous margin instead of hanging
                assertTimeoutPreemptively(Duration.ofSeconds(5), () -> net.sweep(Duration.ofMillis(300), core -> true));
            } finally {
                flooding.set(false);
            }
        }
    }

    @Test
    public void anInterruptedSweepEndsAtOnce() throws Exception {
        try (Loopback net = new Loopback()) {
            AtomicBoolean failed = new AtomicBoolean();
            AtomicBoolean stillInterrupted = new AtomicBoolean();
            Thread sweeper = new Thread(() -> {
                try {
                    net.sweep(Duration.ofSeconds(30), core -> true);
                } catch (IOException | RuntimeException e) {
                    failed.set(true);
                }
                stillInterrupted.set(Thread.currentThread().isInterrupted());
            });
            sweeper.start();
            Thread.sleep(200); // long enough to be waiting in its selector
            sweeper.interrupt();
            sweeper.join(TimeUnit.SECONDS.toMillis(10));

            // a selector no longer blocks an interrupted thread: a sweep that kept going would spin until its
            // deadline instead of waiting for it
            assertFalse(sweeper.isAlive());
            assertFalse(failed.get());
            assertTrue(stillInterrupted.get(), "the interrupt is the caller's to see");
        }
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
