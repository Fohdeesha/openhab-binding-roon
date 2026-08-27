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

/**
 * A core's identity as reported by its registry service. The {@code core_id} equals the {@code unique_id} the
 * same core announces over SOOD discovery, which is what lets a Bridge configured by id find its core at any
 * address.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonCoreInfo {

    private final String coreId;
    private final @Nullable String displayName;
    private final @Nullable String displayVersion;

    public RoonCoreInfo(String coreId, @Nullable String displayName, @Nullable String displayVersion) {
        this.coreId = coreId;
        this.displayName = displayName;
        this.displayVersion = displayVersion;
    }

    /** Returns the core's stable unique id. */
    public String getCoreId() {
        return coreId;
    }

    /** Returns the core's user-visible name, e.g. {@code "Music Server"}, or {@code null} if not reported. */
    public @Nullable String getDisplayName() {
        return displayName;
    }

    /** Returns the core's version string, e.g. {@code "2.71 (build 1683) production"}, or {@code null}. */
    public @Nullable String getDisplayVersion() {
        return displayVersion;
    }

    @Override
    public String toString() {
        return "RoonCoreInfo[" + coreId + ", " + displayName + ", " + displayVersion + "]";
    }
}
