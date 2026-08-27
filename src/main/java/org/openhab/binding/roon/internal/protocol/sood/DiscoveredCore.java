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

import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * One Roon core found by SOOD discovery.
 *
 * <p>
 * The identity is {@link #getUniqueId()}: it is stable across restarts and address changes, and it equals the
 * {@code core_id} the core's registry service reports over MOO. Host and port are merely where the core was
 * seen just now — they can change and are re-resolved by a later sweep, never stored as identity.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class DiscoveredCore {

    private final String uniqueId;
    private final String host;
    private final int httpPort;
    private final @Nullable String displayName;
    private final @Nullable String displayVersion;

    /**
     * Creates a discovery record.
     *
     * @param uniqueId the core's stable unique id, non-empty
     * @param host the host the core was seen at: a numeric IP, or the literal reply-address it asked for
     * @param httpPort the port of the core's HTTP/WebSocket API endpoint, 1..65535
     * @param displayName the core's display name, or {@code null} if it sent none
     * @param displayVersion the core's version string, or {@code null} if it sent none
     */
    public DiscoveredCore(String uniqueId, String host, int httpPort, @Nullable String displayName,
            @Nullable String displayVersion) {
        this.uniqueId = uniqueId;
        this.host = host;
        this.httpPort = httpPort;
        this.displayName = displayName;
        this.displayVersion = displayVersion;
    }

    /** Returns the core's stable unique id — the identity to pair with and deduplicate by. */
    public String getUniqueId() {
        return uniqueId;
    }

    /** Returns the host the core was seen at during this sweep. */
    public String getHost() {
        return host;
    }

    /** Returns the port of the core's HTTP/WebSocket API endpoint ({@code ws://host:port/api}). */
    public int getHttpPort() {
        return httpPort;
    }

    /** Returns the core's display name (e.g. the machine name), or {@code null} if it sent none. */
    public @Nullable String getDisplayName() {
        return displayName;
    }

    /** Returns the core's version string (e.g. {@code 2.71 (build 1683) production}), or {@code null}. */
    public @Nullable String getDisplayVersion() {
        return displayVersion;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof DiscoveredCore other)) {
            return false;
        }
        return uniqueId.equals(other.uniqueId) && host.equals(other.host) && httpPort == other.httpPort
                && Objects.equals(displayName, other.displayName)
                && Objects.equals(displayVersion, other.displayVersion);
    }

    @Override
    public int hashCode() {
        return Objects.hash(uniqueId, host, httpPort, displayName, displayVersion);
    }

    @Override
    public String toString() {
        return "DiscoveredCore[" + uniqueId + " at " + host + ":" + httpPort + ", name=" + displayName + ", version="
                + displayVersion + "]";
    }
}
