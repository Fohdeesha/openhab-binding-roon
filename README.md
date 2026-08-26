# Roon Binding

An [openHAB](https://www.openhab.org) binding for [Roon](https://roonlabs.com), exposing a
Roon Core and its zones to openHAB with channels for playback control, volume, and
now-playing metadata.

**Status: early development — not yet functional.** The project is currently a build
skeleton; the Roon protocol client (discovery, registration, transport) is being
implemented. Nothing below the "Building" section works yet.

## Design

The binding speaks Roon's native extension protocol (SOOD discovery + MOO message framing
over WebSocket) with a protocol client written from scratch in Java, using only what the
openHAB core runtime already provides (Jetty WebSocket via `WebSocketFactory`, Gson). No
third-party dependencies.

Planned Thing model:

```
Bridge  roon:core          — the Roon Core
  Thing roon:zone          — a playback zone
  Thing roon:output        — an output (volume / grouping granularity)
```

Planned zone channels: `control` (Player), `volume` (Dimmer), `mute` (Switch), `title`,
`artist`, `album`, `albumArt` (Image), `duration`, `position`, `shuffle`, `repeat`,
`zoneName`, `state`.

Like every Roon extension, the binding must be authorized once in Roon under
*Settings → Extensions*. The pairing token is persisted by openHAB; no configuration file
editing is required.

## Compatibility

Built against **openHAB 4.3.x** (Java 17 runtime). openHAB 5.x support is planned as a
parallel build from the same source once the binding is functional; a 4.3-built JAR does
not load on 5.x (different Java baseline and core package versions).

## Building

Requires JDK 17 or newer. From the repository root:

```
./mvnw clean install
```

The Maven wrapper downloads Maven itself on first use. `.mvn/maven.config` points Maven at
`.mvn/settings.xml`, which adds openHAB's artifact repository — required because this
bundle builds standalone, outside the `openhab-addons` reactor. Run Maven from the
repository root so that relative path resolves.

The result is `target/org.openhab.binding.roon-<version>.jar`.

## Installing

Copy the built JAR into your openHAB installation's `addons/` folder. openHAB picks it up
automatically.

## License

This project is licensed under the [Eclipse Public License 2.0](LICENSE).
