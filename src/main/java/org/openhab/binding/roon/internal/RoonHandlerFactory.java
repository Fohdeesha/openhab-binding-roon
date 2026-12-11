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

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.handler.RoonCoreBridgeHandler;
import org.openhab.binding.roon.internal.handler.RoonOutputHandler;
import org.openhab.binding.roon.internal.handler.RoonZoneHandler;
import org.openhab.binding.roon.internal.protocol.sood.SoodDiscoveryClient;
import org.openhab.binding.roon.internal.transport.JettyRoonSessionOpener;
import org.openhab.core.io.net.http.WebSocketFactory;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.binding.BaseThingHandlerFactory;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.ThingHandlerFactory;
import org.osgi.framework.Bundle;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * The {@link RoonHandlerFactory} is responsible for creating things and thing
 * handlers.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
@Component(configurationPid = "binding.roon", service = ThingHandlerFactory.class)
public class RoonHandlerFactory extends BaseThingHandlerFactory {

    private static final Set<ThingTypeUID> SUPPORTED_THING_TYPES_UIDS = Set.of(RoonBindingConstants.THING_TYPE_CORE,
            RoonBindingConstants.THING_TYPE_ZONE, RoonBindingConstants.THING_TYPE_OUTPUT);

    private final WebSocketFactory webSocketFactory;
    private final StorageService storageService;

    @Activate
    public RoonHandlerFactory(@Reference WebSocketFactory webSocketFactory, @Reference StorageService storageService) {
        this.webSocketFactory = webSocketFactory;
        this.storageService = storageService;
    }

    @Override
    public boolean supportsThingType(ThingTypeUID thingTypeUID) {
        return SUPPORTED_THING_TYPES_UIDS.contains(thingTypeUID);
    }

    @Override
    protected @Nullable ThingHandler createHandler(Thing thing) {
        if (RoonBindingConstants.THING_TYPE_CORE.equals(thing.getThingTypeUID()) && thing instanceof Bridge bridge) {
            Storage<String> tokenStorage = storageService.getStorage(RoonBindingConstants.TOKEN_STORAGE_NAME,
                    getClass().getClassLoader());
            return new RoonCoreBridgeHandler(bridge, new JettyRoonSessionOpener(webSocketFactory, displayVersion()),
                    new SoodDiscoveryClient()::locate, tokenStorage);
        }
        if (RoonBindingConstants.THING_TYPE_ZONE.equals(thing.getThingTypeUID())) {
            return new RoonZoneHandler(thing);
        }
        if (RoonBindingConstants.THING_TYPE_OUTPUT.equals(thing.getThingTypeUID())) {
            return new RoonOutputHandler(thing);
        }
        return null;
    }

    /** The version shown for this extension in Roon; the bundle's version, coming from the build. */
    private String displayVersion() {
        Bundle bundle = bundleContext.getBundle();
        return bundle.getVersion().toString();
    }
}
