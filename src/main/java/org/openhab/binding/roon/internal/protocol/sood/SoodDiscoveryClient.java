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

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds Roon cores on the local network with one-shot SOOD sweeps.
 *
 * <p>
 * A sweep sends a discovery query from every usable IPv4 interface — to the SOOD multicast group <em>and</em>
 * to the interface's network broadcast address (multicast alone is known not to reach every core), plus once
 * from an unbound wildcard socket — and then listens for responses until the sweep duration elapses,
 * reporting each core to the listener as it appears. Sockets are created fresh per sweep, so interface
 * changes are picked up by the next sweep.
 *
 * <p>
 * Cores reply <em>unicast to the socket the query came from</em>, so every send socket is also a receive
 * socket. Nothing binds port 9003 and no multicast group is joined: replies do not arrive there (verified
 * against a live core), it avoids clashing with a Roon application running on the same machine, and it keeps
 * our own looped-back multicast queries out of the receive path entirely. Junk datagrams — malformed, wrong
 * type, wrong service — are dropped silently: the sweep shares the network with arbitrary senders. A sweep
 * that finds no cores is not an error; the listener is simply never called. Interrupting the sweeping thread
 * ends the sweep at once, with the thread's interrupt status left set.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class SoodDiscoveryClient {

    /** How long after the first query volley the second one goes out, if the sweep is long enough. */
    private static final long SECOND_VOLLEY_DELAY_NANOS = TimeUnit.MILLISECONDS.toNanos(1200);
    /** Reads per readiness of a socket, so that a host flooding it cannot hold the sweep past its deadline. */
    private static final int MAX_DATAGRAMS_PER_DRAIN = 64;

    private final Logger logger = LoggerFactory.getLogger(SoodDiscoveryClient.class);

    /**
     * Receives the cores a sweep finds, one call per distinct core, on the thread running the sweep.
     */
    @FunctionalInterface
    public interface CoreListener {

        /**
         * Called when a sweep sees a core's first response.
         *
         * @param core the discovered core
         * @return whether to keep sweeping; {@code false} ends the sweep at once
         */
        boolean coreDiscovered(DiscoveredCore core);
    }

    /** A send-and-receive socket on one interface address, with that interface's broadcast target, if any. */
    record Sender(DatagramChannel channel, @Nullable InetSocketAddress broadcastTarget) {
    }

    /**
     * Runs one discovery sweep and blocks until it completes.
     *
     * @param duration how long to listen for responses; queries go out at the start and again after
     *            ~1.2 seconds
     * @param listener called once per distinct core (deduplicated by unique id within the sweep)
     * @throws IOException if no socket at all could be set up — single-interface failures are only logged
     */
    public void sweep(Duration duration, CoreListener listener) throws IOException {
        InetSocketAddress groupTarget = new InetSocketAddress(InetAddress.getByName(SoodProtocol.MULTICAST_GROUP),
                SoodProtocol.SOOD_PORT);
        List<Sender> senders = new ArrayList<>();
        try (Selector selector = Selector.open()) {
            openSenders(selector, senders);
            if (senders.isEmpty()) {
                throw new IOException("No usable IPv4 network interface for SOOD discovery");
            }
            run(selector, senders, groupTarget, duration, listener);
        } finally {
            for (Sender sender : senders) {
                try {
                    sender.channel().close();
                } catch (IOException e) {
                    logger.debug("Closing a discovery socket failed: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * Looks for one specific core with a sweep that ends as soon as that core answers.
     *
     * @param uniqueId the core's unique id
     * @param timeout how long to look; the call blocks for up to this long
     * @return the core as discovered, or {@code null} if it did not answer in time
     * @throws IOException if no socket at all could be set up
     */
    public @Nullable DiscoveredCore locate(String uniqueId, Duration timeout) throws IOException {
        AtomicReference<@Nullable DiscoveredCore> match = new AtomicReference<>();
        sweep(timeout, core -> {
            if (!uniqueId.equals(core.uniqueId())) {
                return true;
            }
            match.set(core);
            return false;
        });
        return match.get();
    }

    /**
     * The sweep proper, over sockets that are already open and registered with the selector: sends the query
     * volleys and reports the responses until the duration elapses, the listener ends it, or the thread is
     * interrupted.
     */
    void run(Selector selector, List<Sender> senders, InetSocketAddress groupTarget, Duration duration,
            CoreListener listener) throws IOException {
        long start = System.nanoTime();
        long deadline = start + duration.toNanos();
        byte[] query = SoodCodec.encode(SoodMessage.query() //
                .property(SoodProtocol.PROP_QUERY_SERVICE_ID, SoodProtocol.CORE_SERVICE_ID) //
                .property(SoodProtocol.PROP_TID, UUID.randomUUID().toString()) //
                .build());
        sendVolley(senders, query, groupTarget);
        long secondVolleyAt = start + Math.min(SECOND_VOLLEY_DELAY_NANOS, duration.toNanos() / 2);
        boolean secondVolleyPending = true;

        ByteBuffer buffer = ByteBuffer.allocate(65535);
        Set<String> seenUniqueIds = new HashSet<>();
        // a selector never blocks an interrupted thread, so a cancelled sweep that kept going would spin at
        // full speed until its deadline
        while (!Thread.currentThread().isInterrupted()) {
            long now = System.nanoTime();
            if (now >= deadline) {
                return;
            }
            long nextWake = secondVolleyPending ? Math.min(deadline, secondVolleyAt) : deadline;
            selector.select(Math.max(1, (nextWake - now) / 1_000_000));
            if (secondVolleyPending && System.nanoTime() >= secondVolleyAt) {
                sendVolley(senders, query, groupTarget);
                secondVolleyPending = false;
            }
            Iterator<SelectionKey> keys = selector.selectedKeys().iterator();
            while (keys.hasNext()) {
                SelectionKey key = keys.next();
                keys.remove();
                if (key.isValid() && key.isReadable()
                        && !drain((DatagramChannel) key.channel(), buffer, seenUniqueIds, listener)) {
                    return;
                }
            }
        }
    }

    /** Opens one channel per IPv4 interface address, plus the unbound wildcard channel. */
    void openSenders(Selector selector, List<Sender> senders) throws IOException {
        for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!isUsable(networkInterface)) {
                continue;
            }
            for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()) {
                if (!(interfaceAddress.getAddress() instanceof Inet4Address address)) {
                    continue;
                }
                try {
                    DatagramChannel channel = DatagramChannel.open(StandardProtocolFamily.INET);
                    try {
                        channel.bind(new InetSocketAddress(address, 0));
                        channel.setOption(StandardSocketOptions.SO_BROADCAST, true);
                        channel.setOption(StandardSocketOptions.IP_MULTICAST_IF, networkInterface);
                        channel.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 1);
                        channel.configureBlocking(false);
                        channel.register(selector, SelectionKey.OP_READ);
                    } catch (IOException e) {
                        channel.close();
                        throw e;
                    }
                    InetAddress broadcast = interfaceAddress.getBroadcast();
                    senders.add(new Sender(channel,
                            broadcast == null ? null : new InetSocketAddress(broadcast, SoodProtocol.SOOD_PORT)));
                } catch (IOException e) {
                    logger.debug("Skipping interface address {}: {}", address.getHostAddress(), e.getMessage());
                }
            }
        }
        try {
            DatagramChannel wildcard = DatagramChannel.open(StandardProtocolFamily.INET);
            try {
                wildcard.bind(new InetSocketAddress(0)); // sends to the multicast group only, never broadcasts
                wildcard.configureBlocking(false);
                wildcard.register(selector, SelectionKey.OP_READ);
            } catch (IOException e) {
                wildcard.close();
                throw e;
            }
            senders.add(new Sender(wildcard, null));
        } catch (IOException e) {
            logger.debug("Skipping the wildcard discovery socket: {}", e.getMessage());
        }
    }

    private static boolean isUsable(NetworkInterface networkInterface) {
        try {
            return networkInterface.isUp() && !networkInterface.isLoopback();
        } catch (SocketException e) {
            return false; // the interface went away between being listed and being asked
        }
    }

    /** Sends the query on every channel to the multicast group, and to each interface's broadcast address. */
    private void sendVolley(List<Sender> senders, byte[] query, InetSocketAddress groupTarget) {
        for (Sender sender : senders) {
            try {
                sender.channel().send(ByteBuffer.wrap(query), groupTarget);
            } catch (IOException e) {
                logger.debug("Multicast query send failed: {}", e.getMessage());
            }
            InetSocketAddress broadcastTarget = sender.broadcastTarget();
            if (broadcastTarget != null) {
                try {
                    sender.channel().send(ByteBuffer.wrap(query), broadcastTarget);
                } catch (IOException e) {
                    logger.debug("Broadcast query send failed: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * Reads the datagrams pending on one channel — at most {@link #MAX_DATAGRAMS_PER_DRAIN}, the rest after the
     * next select — and reports new cores to the listener. Returns {@code false} once the listener has ended the
     * sweep.
     */
    private boolean drain(DatagramChannel channel, ByteBuffer buffer, Set<String> seenUniqueIds,
            CoreListener listener) {
        for (int i = 0; i < MAX_DATAGRAMS_PER_DRAIN; i++) {
            buffer.clear();
            SocketAddress source;
            try {
                source = channel.receive(buffer);
            } catch (IOException e) {
                // e.g. an ICMP port-unreachable of an earlier broadcast surfacing here on Windows; each receive
                // call consumes one pending error
                logger.trace("Receive on a discovery socket failed: {}", e.getMessage());
                continue;
            }
            if (source == null) {
                return true;
            }
            buffer.flip();
            byte[] datagram = new byte[buffer.remaining()];
            buffer.get(datagram);
            if (!(source instanceof InetSocketAddress inetSource)) {
                continue;
            }
            DiscoveredCore core = parseResponse(datagram, inetSource.getAddress().getHostAddress());
            if (core != null && seenUniqueIds.add(core.uniqueId())) {
                logger.debug("Discovered {}", core);
                if (!listener.coreDiscovered(core)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Turns one received datagram into a discovered core, or {@code null} for anything that is not a
     * well-formed core response: undecodable datagrams, queries (including our own), responses for other
     * services, and responses without a usable unique id or HTTP port. A {@code _replyaddr} property, when
     * present and non-empty, overrides the datagram's source address, as the protocol demands.
     *
     * @param datagram the received datagram, trimmed to its length
     * @param sourceHost the numeric source address the datagram came from
     * @return the core, or {@code null} to drop the datagram
     */
    static @Nullable DiscoveredCore parseResponse(byte[] datagram, String sourceHost) {
        SoodMessage message;
        try {
            message = SoodCodec.decode(datagram);
        } catch (SoodDecodeException e) {
            return null;
        }
        if (!message.isResponse()) {
            return null;
        }
        if (!SoodProtocol.CORE_SERVICE_ID.equals(message.getProperty(SoodProtocol.PROP_SERVICE_ID))) {
            return null;
        }
        String uniqueId = message.getProperty(SoodProtocol.PROP_UNIQUE_ID);
        if (uniqueId == null || uniqueId.isEmpty()) {
            return null;
        }
        String portText = message.getProperty(SoodProtocol.PROP_HTTP_PORT);
        if (portText == null) {
            return null;
        }
        int httpPort;
        try {
            httpPort = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            return null;
        }
        if (httpPort < 1 || httpPort > 65535) {
            return null;
        }
        String replyAddress = message.getProperty(SoodProtocol.PROP_REPLY_ADDRESS);
        if (replyAddress != null && replyAddress.isEmpty()) {
            return null;
        }
        return new DiscoveredCore(uniqueId, replyAddress != null ? replyAddress : sourceHost, httpPort,
                message.getProperty(SoodProtocol.PROP_NAME), message.getProperty(SoodProtocol.PROP_DISPLAY_VERSION));
    }
}
