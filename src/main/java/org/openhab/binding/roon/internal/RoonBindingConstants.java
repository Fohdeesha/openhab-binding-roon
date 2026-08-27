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
package org.openhab.binding.roon.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.thing.ThingTypeUID;

/**
 * The {@link RoonBindingConstants} class defines common constants, which are
 * used across the whole binding.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonBindingConstants {

    public static final String BINDING_ID = "roon";

    // List of all Thing Type UIDs
    public static final ThingTypeUID THING_TYPE_CORE = new ThingTypeUID(BINDING_ID, "core");
    public static final ThingTypeUID THING_TYPE_ZONE = new ThingTypeUID(BINDING_ID, "zone");
    public static final ThingTypeUID THING_TYPE_OUTPUT = new ThingTypeUID(BINDING_ID, "output");

    // Bridge configuration parameter names, matching OH-INF/thing/thing-types.xml
    public static final String CONFIG_UNIQUE_ID = "uniqueId";
    public static final String CONFIG_HOST = "host";
    public static final String CONFIG_PORT = "port";

    // Zone and output Thing configuration parameter names, matching OH-INF/thing/thing-types.xml
    public static final String CONFIG_ZONE_ID = "zoneId";
    public static final String CONFIG_OUTPUT_ID = "outputId";

    // Channels of a zone Thing
    public static final String CHANNEL_CONTROL = "control";
    public static final String CHANNEL_STATE = "state";
    public static final String CHANNEL_TITLE = "title";
    public static final String CHANNEL_ARTIST = "artist";
    public static final String CHANNEL_ALBUM = "album";
    public static final String CHANNEL_ALBUM_ART = "albumArt";
    public static final String CHANNEL_DURATION = "duration";
    public static final String CHANNEL_POSITION = "position";
    public static final String CHANNEL_SHUFFLE = "shuffle";
    public static final String CHANNEL_REPEAT = "repeat";
    public static final String CHANNEL_STOP = "stop";
    public static final String CHANNEL_ZONE_NAME = "zoneName";

    // Channels of an output Thing
    public static final String CHANNEL_VOLUME = "volume";
    public static final String CHANNEL_MUTE = "mute";

    // Informational Thing properties maintained by discovery and the bridge handler
    public static final String PROPERTY_DISPLAY_NAME = "displayName";
    public static final String PROPERTY_DISPLAY_VERSION = "displayVersion";
    public static final String PROPERTY_LAST_SEEN_ADDRESS = "lastSeenAddress";
    public static final String PROPERTY_CORE_ID = "coreId";

    /** The standard port of a core's HTTP/WebSocket API endpoint. */
    public static final int DEFAULT_HTTP_PORT = 9330;

    /** Name of the openHAB storage holding registration tokens, keyed by core id. */
    public static final String TOKEN_STORAGE_NAME = "roon.tokens";
}
