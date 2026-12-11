# Roon Binding

Control [Roon](https://roonlabs.com) from [openHAB](https://www.openhab.org): play, pause, skip, seek, shuffle and
repeat, see what's playing with album art, and set volume and mute on each output.

It talks to the Roon Core directly, so there's nothing else to install or run. It's a community binding, not part of
the official openHAB add-ons (yet).

## Install

1. Download the JAR from the [latest release](https://github.com/Fohdeesha/openhab-binding-roon/releases/latest).
2. Drop it in openHAB's `addons` folder:
   - Linux packages and openHABian: `/usr/share/openhab/addons`
   - Docker: `/openhab/addons`
   - Windows or manual installs: `addons` in the openHAB folder
3. Your Roon Core shows up in the Inbox. Add it.
4. In Roon, go to Settings → Extensions and enable **openHAB Roon Binding**.
5. Your zones and outputs show up in the Inbox. Add the ones you want.

Needs openHAB 4.3 (tested on 4.3.7). openHAB 5 isn't supported yet.

To update, delete the old JAR from `addons` and drop in the new one. You won't have to enable it in Roon again.

### Core not showing up?

Discovery only works when openHAB and Roon are on the same network (for Docker, that means host networking). If
that's not your setup, add a Roon Core Thing by hand and set its Host to the core's IP.

## Things

| Thing         | What it is                                         |
|---------------|----------------------------------------------------|
| `roon:core`   | Your Roon Core, the Bridge for everything else     |
| `roon:zone`   | A zone: one or more outputs playing the same thing |
| `roon:output` | A single audio device                              |

Grouping outputs in Roon makes a new zone with a new id, so a zone Thing for a group only lasts as long as the group.
Outputs stay the same however you group them.

Removing the Roon Core Thing forgets the pairing, so you'd have to enable the extension in Roon again.

### Settings

Roon Core (needs `uniqueId`, `host`, or both):

| Setting    | What it does                                                                                 |
|------------|----------------------------------------------------------------------------------------------|
| `uniqueId` | The core's id. Discovery fills it in and uses it to find the core even if its IP changes.   |
| `host`     | The core's IP or host name, for when discovery can't reach it. Tried first if both are set. |
| `port`     | The core's API port, only used with `host`. Default `9330`.                                 |

Roon Zone: `zoneId` (filled in by discovery) and `albumArtSize`, the size album art is fetched at (100 to 2000 px,
default 500).

Roon Output: `outputId` (filled in by discovery).

## Channels

Zone:

| Channel    | Type        | Notes                                                                  |
|------------|-------------|------------------------------------------------------------------------|
| `control`  | Player      | Play, pause, next, previous. Rewind and fast-forward jump 10 seconds. |
| `stop`     | Switch      | Send `ON` to stop and free up the audio device.                        |
| `state`    | String      | `playing`, `loading`, `paused` or `stopped`. Read-only.                |
| `title`    | String      | Read-only.                                                             |
| `artist`   | String      | Read-only.                                                             |
| `album`    | String      | Read-only.                                                             |
| `albumArt` | Image       | Cover of the current track. Read-only, only fetched while it's linked. |
| `duration` | Number:Time | Track length. Read-only.                                               |
| `position` | Number:Time | Where you are in the track. Send a time to seek.                       |
| `shuffle`  | Switch      |                                                                        |
| `repeat`   | String      | `disabled`, `loop` or `loop_one`. Send `next` to cycle through them.   |
| `zoneName` | String      | The zone's name in Roon. Read-only, advanced.                          |

Output:

| Channel  | Type   | Notes                                                                                        |
|----------|--------|----------------------------------------------------------------------------------------------|
| `volume` | Dimmer | Percent of the device's range. `INCREASE`/`DECREASE` move one step, `ON`/`OFF` unmute/mute. |
| `mute`   | Switch |                                                                                              |

Fixed-volume outputs show both as undefined. Outputs that can only step up and down don't show a level, but still
take `INCREASE`/`DECREASE` and mute.

## Example

The Inbox is the easy way. If you'd rather use text files, copy the ids from the Inbox entries.

`roon.things`:

```
Bridge roon:core:home [ uniqueId="<core id>" ] {
    Thing zone   bedroom [ zoneId="<zone id>" ]
    Thing output bedroom [ outputId="<output id>" ]
}
```

No discovery on your network? Use `Bridge roon:core:home [ host="192.168.1.50" ]` instead.

`roon.items`:

```
Player      Bedroom_Control  { channel="roon:zone:home:bedroom:control" }
String      Bedroom_Title    { channel="roon:zone:home:bedroom:title" }
Image       Bedroom_Art      { channel="roon:zone:home:bedroom:albumArt" }
Number:Time Bedroom_Position { channel="roon:zone:home:bedroom:position" }
Dimmer      Bedroom_Volume   { channel="roon:output:home:bedroom:volume" }
```

## Not there yet

- Grouping zones and moving playback between them
- Browsing or searching your library
- openHAB 5

## Building

Needs JDK 17 or newer. From the repo root:

```
./mvnw clean install
```

Use `mvnw.cmd` on Windows. The JAR lands in `target/`. Run it from the repo root, since that's where Maven picks up
the settings in `.mvn/` that point it at openHAB's repo.

## License

[EPL-2.0](LICENSE)
