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

/**
 * Handle on one subscription opened with {@link RoonSession#subscribe}.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface RoonSubscription {

    /**
     * Asks the core to stop the subscription's stream; the still-open subscribe exchange then ends with
     * {@code COMPLETE Unsubscribed}. Idempotent, never throws — once the session is over there is nothing left
     * to unsubscribe from and the call does nothing.
     */
    void unsubscribe();
}
