# Roon Binding

An [openHAB](https://www.openhab.org) binding for [Roon](https://roonlabs.com). It finds the
Roon Core on your network and exposes its zones and outputs as Things: playback control,
now-playing metadata with album art, volume and mute.

The binding speaks Roon's native extension protocol (SOOD discovery, MOO messages over
WebSocket) with a client written from scratch in Java, using only what the openHAB runtime
already provides. No third-party dependencies and no sidecar process.

## Supported Things

| Thing       | Type                 | What it is                                                  |
|-------------|----------------------|-------------------------------------------------------------|
| Roon Core   | `roon:core` (Bridge) | The Roon Core (Roon Server)                                 |
| Roon Zone   | `roon:zone`          | A playback zone: one or more outputs playing the same thing |
| Roon Output | `roon:output`        | One audio output device                                     |

Grouping outputs in Roon forms a new zone with a new id, so the Thing of a grouped zone lasts
only as long as that grouping. Outputs keep their identity however they are grouped.

## Setup

1. Copy the JAR into openHAB's `addons/` folder.
2. The core appears in the inbox; add it. (Or create the Bridge by hand and give it the
   core's `host`.)
3. In Roon, open *Settings → Extensions* and enable **openHAB Roon Binding**. Until then the
   Bridge waits as `OFFLINE (CONFIGURATION_PENDING)`. This is needed once: openHAB stores the
   pairing token, and removing the Bridge forgets it.
4. The core's zones and outputs appear in the inbox.

## Configuration

Bridge `roon:core` (set at least one of `uniqueId` and `host`):

| Parameter  | Description                                                                                             |
|------------|---------------------------------------------------------------------------------------------------------|
| `uniqueId` | Id of the core, filled by discovery. The core is located on the network by it, so its address may change. |
| `host`     | Host name or IP address, for networks where discovery cannot work. Tried first when both are set.       |
| `port`     | Port of the core's HTTP API. Only used with `host`. Default `9330`.                                     |

Thing `roon:zone`:

| Parameter      | Description                                                              |
|----------------|--------------------------------------------------------------------------|
| `zoneId`       | Id of the zone, filled by discovery.                                     |
| `albumArtSize` | Size in pixels the album art is fetched at, 100 to 2000. Default `500`.  |

Thing `roon:output`: `outputId`, filled by discovery.

## Channels

Zone:

| Channel    | Item type   | Description                                                                         |
|------------|-------------|-------------------------------------------------------------------------------------|
| `control`  | Player      | Play, pause, next, previous. Rewind and fast-forward skip 10 seconds.               |
| `stop`     | Switch      | `ON` stops playback and releases the audio device. Holds no state.                  |
| `state`    | String      | `playing`, `loading`, `paused` or `stopped`. Read-only.                             |
| `title`    | String      | Read-only.                                                                          |
| `artist`   | String      | Read-only.                                                                          |
| `album`    | String      | Read-only.                                                                          |
| `albumArt` | Image       | Cover art of the current track. Read-only; fetched only while an item is linked.    |
| `duration` | Number:Time | Length of the current track. Read-only.                                             |
| `position` | Number:Time | Position within the track. Sending a time seeks.                                    |
| `shuffle`  | Switch      |                                                                                     |
| `repeat`   | String      | `disabled`, `loop` or `loop_one`. The command `next` cycles through them.           |
| `zoneName` | String      | The zone's name in Roon. Read-only, advanced.                                       |

Output:

| Channel  | Item type | Description                                                                                         |
|----------|-----------|-----------------------------------------------------------------------------------------------------|
| `volume` | Dimmer    | Percent of the device's range. `INCREASE`/`DECREASE` move one device step; `ON`/`OFF` unmute/mute.  |
| `mute`   | Switch    |                                                                                                     |

An output without a volume control in Roon (fixed volume) shows both channels as undefined.
One that only steps up and down has no level to show, but takes `INCREASE`/`DECREASE` and mute.

## Example

```
Bridge roon:core:home [ uniqueId="<core id>" ] {
    Thing zone   bedroom [ zoneId="<zone id>" ]
    Thing output bedroom [ outputId="<output id>" ]
}
```

```
Player      Bedroom_Control  { channel="roon:zone:home:bedroom:control" }
String      Bedroom_Title    { channel="roon:zone:home:bedroom:title" }
Image       Bedroom_Art      { channel="roon:zone:home:bedroom:albumArt" }
Number:Time Bedroom_Position { channel="roon:zone:home:bedroom:position" }
Dimmer      Bedroom_Volume   { channel="roon:output:home:bedroom:volume" }
```

## Compatibility

Built against **openHAB 4.3.x** (Java 17 runtime). A 4.3-built JAR does not load on
openHAB 5.x (different Java baseline and core package versions); 5.x support is planned as a
parallel build from the same source.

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

## License

This project is licensed under the [Eclipse Public License 2.0](LICENSE).
