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
 * Supplies the persisted registration token for a core. Consulted only after the core's identity is known,
 * because tokens are per core.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface RoonTokenSource {

    /**
     * Returns the token to register with at the given core.
     *
     * @param coreId the core's unique id
     * @return the persisted token, or {@code null} to register afresh (which requires the user to approve the
     *         extension in Roon)
     */
    @Nullable
    String tokenFor(String coreId);
}
