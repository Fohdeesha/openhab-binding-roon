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
package org.openhab.binding.roon.internal.protocol.rpc;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A message that is well-formed MOO but unusable at the RPC level, e.g. a body that claims to be JSON and does
 * not parse. The first-party client treats this as fatal for the connection, and so do we.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class MooRpcException extends Exception {

    private static final long serialVersionUID = 1L;

    public MooRpcException(String message) {
        super(message);
    }

    public MooRpcException(String message, Throwable cause) {
        super(message, cause);
    }
}
