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
package org.openhab.binding.roon.internal.api;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Receiver of one {@link RoonTransport#fetchImage} result. Exactly one of the three methods is called, on the
 * connection's receive thread.
 *
 * <p>
 * The distinction between the two failure shapes matters to callers: {@link #onRefused} means the core
 * answered and did not serve <em>this key</em> — asking again for the same key would get the same answer —
 * while {@link #onUnavailable} means there was no (working) connection to ask on, which says nothing about the
 * key at all.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface RoonImageCallback {

    /**
     * The core served the image.
     *
     * @param bytes the raw image data; never empty
     * @param contentType the image's MIME type, e.g. {@code image/jpeg}
     */
    void onImage(byte[] bytes, String contentType);

    /**
     * The core answered but did not serve the image.
     *
     * @param reason the response name the core gave, for logging
     */
    void onRefused(String reason);

    /** There was no connection to fetch on, or it was lost before the answer arrived. */
    void onUnavailable();
}
