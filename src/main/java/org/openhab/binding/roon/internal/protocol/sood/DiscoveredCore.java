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
import org.eclipse.jdt.annotation.Nullable;

/**
 * One Roon core found by SOOD discovery.
 *
 * <p>
 * The identity is {@link #uniqueId()}: it is stable across restarts and address changes, and it equals the
 * {@code core_id} the core's registry service reports over MOO. Host and port are merely where the core was
 * seen just now — they can change and are re-resolved by a later sweep, never stored as identity.
 *
 * @param uniqueId the core's stable unique id, non-empty
 * @param host the host the core was seen at: a numeric IP, or the literal reply-address it asked for
 * @param httpPort the port of the core's HTTP/WebSocket API endpoint ({@code ws://host:port/api}), 1..65535
 * @param displayName the core's display name, e.g. its machine name, or {@code null} if it sent none
 * @param displayVersion the core's version string, e.g. {@code 2.71 (build 1683) production}, or {@code null}
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public record DiscoveredCore(String uniqueId, String host, int httpPort, @Nullable String displayName,
        @Nullable String displayVersion) {
}
