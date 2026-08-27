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
package org.openhab.binding.roon.internal.session;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * This binding's identity towards a Roon core, and the Roon service names it deals in.
 *
 * <p>
 * The extension id is the identity key: the core's user approval and the issued token attach to it. The other
 * identity fields are cosmetic, shown in Roon under <em>Settings → Extensions</em>.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonExtension {

    /** The stable identity this binding registers as. */
    public static final String EXTENSION_ID = "org.openhab.binding.roon";
    public static final String DISPLAY_NAME = "openHAB Roon Binding";
    public static final String PUBLISHER = "Fohdeesha";
    public static final String EMAIL = "jon@fohdeesha.com";

    /** Registration and information; usable without any authorization. */
    public static final String SERVICE_REGISTRY = "com.roonlabs.registry:1";
    /** Zones, outputs and playback control. */
    public static final String SERVICE_TRANSPORT = "com.roonlabs.transport:2";
    /** Library and radio browsing. */
    public static final String SERVICE_BROWSE = "com.roonlabs.browse:1";
    /** Album art and other images. */
    public static final String SERVICE_IMAGE = "com.roonlabs.image:1";
    /** The liveness service the core calls on <em>us</em> every 2 seconds. */
    public static final String SERVICE_PING = "com.roonlabs.ping:1";

    private RoonExtension() {
    }

    /**
     * Builds the JSON body of a {@code registry:1/register} request.
     *
     * @param displayVersion the version string shown for this extension in Roon
     * @param token the persisted token, or {@code null} on a fresh registration
     * @return the request body
     */
    public static JsonObject registerBody(String displayVersion, @Nullable String token) {
        JsonObject body = new JsonObject();
        body.addProperty("extension_id", EXTENSION_ID);
        body.addProperty("display_name", DISPLAY_NAME);
        body.addProperty("display_version", displayVersion);
        body.addProperty("publisher", PUBLISHER);
        body.addProperty("email", EMAIL);
        JsonArray required = new JsonArray();
        required.add(SERVICE_TRANSPORT);
        required.add(SERVICE_BROWSE);
        required.add(SERVICE_IMAGE);
        body.add("required_services", required);
        body.add("optional_services", new JsonArray());
        JsonArray provided = new JsonArray();
        provided.add(SERVICE_PING);
        body.add("provided_services", provided);
        if (token != null) {
            body.addProperty("token", token);
        }
        return body;
    }
}
