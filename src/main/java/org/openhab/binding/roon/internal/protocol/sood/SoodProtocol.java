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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Protocol constants for SOOD, the UDP protocol used to discover Roon cores on the local network.
 *
 * <p>
 * Discovery works by sending a {@link #TYPE_QUERY query} datagram carrying
 * {@link #PROP_QUERY_SERVICE_ID} = {@link #CORE_SERVICE_ID} to {@link #MULTICAST_GROUP}:{@link #SOOD_PORT}
 * <em>and</em> to the network broadcast address (multicast alone is known not to reach every core). Cores
 * answer with a {@link #TYPE_RESPONSE response} datagram to the query's source address, carrying at least
 * {@link #PROP_SERVICE_ID}, {@link #PROP_UNIQUE_ID} and {@link #PROP_HTTP_PORT} — the port for the
 * {@code ws://host:port/api} WebSocket endpoint.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class SoodProtocol {

    /** UDP port SOOD queries are sent to and cores listen on. */
    public static final int SOOD_PORT = 9003;

    /** Multicast group SOOD queries are sent to. */
    public static final String MULTICAST_GROUP = "239.255.90.90";

    /** The well-known SOOD service id of a Roon core: sent in queries, echoed by cores in responses. */
    public static final String CORE_SERVICE_ID = "00720724-5143-4a9b-abac-0e50cba674bb";

    /** Message type of a discovery query. */
    public static final char TYPE_QUERY = 'Q';

    /** Message type of a discovery response. */
    public static final char TYPE_RESPONSE = 'R';

    /** Query property naming the service id being looked for. */
    public static final String PROP_QUERY_SERVICE_ID = "query_service_id";

    /** Response property echoing the core's service id; discovery filters on it matching {@link #CORE_SERVICE_ID}. */
    public static final String PROP_SERVICE_ID = "service_id";

    /** Response property carrying the core's stable unique id — the deduplication key across responses. */
    public static final String PROP_UNIQUE_ID = "unique_id";

    /** Response property carrying the port of the core's HTTP/WebSocket API endpoint. */
    public static final String PROP_HTTP_PORT = "http_port";

    /** Response property carrying the core's display name, e.g. its machine name (observed live). */
    public static final String PROP_NAME = "name";

    /** Response property carrying the core's version string, e.g. {@code 2.71 (build 1683) production}. */
    public static final String PROP_DISPLAY_VERSION = "display_version";

    /** Transaction id: generated fresh per query, echoed in responses. The first-party client never checks it. */
    public static final String PROP_TID = "_tid";

    /**
     * When present in a message, the sender asks that replies go to this address instead of the datagram's
     * source address. The discovery client is responsible for honouring it.
     */
    public static final String PROP_REPLY_ADDRESS = "_replyaddr";

    /** Companion of {@link #PROP_REPLY_ADDRESS} for the port. */
    public static final String PROP_REPLY_PORT = "_replyport";

    private SoodProtocol() {
    }
}
