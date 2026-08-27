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

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The content of one {@code Registered} notification: the core has accepted (or re-accepted) this extension.
 * Arrives at least once per connection and possibly again later — the token can be reassigned, which is why the
 * caller persists it on every notification, not just the first.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonRegistration {

    private final RoonCoreInfo coreInfo;
    private final @Nullable String token;
    private final List<String> grantedServices;
    private final int httpPort;
    private final @Nullable String extensionHost;

    public RoonRegistration(RoonCoreInfo coreInfo, @Nullable String token, List<String> grantedServices, int httpPort,
            @Nullable String extensionHost) {
        this.coreInfo = coreInfo;
        this.token = token;
        this.grantedServices = List.copyOf(grantedServices);
        this.httpPort = httpPort;
        this.extensionHost = extensionHost;
    }

    /** Returns the identity of the core that registered us. */
    public RoonCoreInfo getCoreInfo() {
        return coreInfo;
    }

    /**
     * Returns the token to present on the next registration, or {@code null} in the anomalous case of a
     * {@code Registered} without one. Persist it every time: the core may hand out a new one.
     */
    public @Nullable String getToken() {
        return token;
    }

    /** Returns the services the core granted us, e.g. {@code com.roonlabs.transport:2}. */
    public List<String> getGrantedServices() {
        return grantedServices;
    }

    /** Returns the core's HTTP API port as reported in the registration, or {@code -1} if not reported. */
    public int getHttpPort() {
        return httpPort;
    }

    /** Returns this extension's address as the core sees it, or {@code null} if not reported. */
    public @Nullable String getExtensionHost() {
        return extensionHost;
    }

    @Override
    public String toString() {
        // deliberately omits the token: it is a credential and has no place in logs
        return "RoonRegistration[" + coreInfo + ", granted=" + grantedServices + ", httpPort=" + httpPort
                + ", extensionHost=" + extensionHost + "]";
    }
}
