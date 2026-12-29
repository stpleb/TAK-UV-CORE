# Field extras: relay mesh, repeater directory, key-up

Three UV-PRO features added on top of UV-CORE 3.0.2 (branch `field-extras`). They fill the
gaps between UV-CORE and the commercial RadioRelay plugin. Everything else UV-CORE does is
unchanged.

All three live in one new panel section, **RELAY, REPEATERS AND KEY-UP**, just above
**SETTINGS** in the UV-CORE panel. The section hides with the other UV-PRO controls when the
radio profile is set to MeshCore only.

## 1. RF relay mesh

Multi-hop relay of UV-CORE traffic (positions, GeoChat, CoT, pings, ACKs) on the UV-PRO's
current channel. A teammate two ridgelines away still gets your position if someone in the
middle has relay on.

### How it works

- With relay on, every frame you originate carries one AX.25 digipeater entry `RLY-n`, where
  n is your hop budget (Maximum hops, default 2).
- A relaying station that hears a new frame with `RLY-n` (n > 0) waits a random 0.4 to 2.5 s,
  then re-sends it as `...,MYCALL*,RLY-(n-1)`. The info field is never touched, so encrypted
  traffic relays without the relay knowing the shared secret.
- If, while waiting, it hears another station relay the same frame, it cancels its own copy.
  Two relays in the same spot do not both transmit.
- Everyone drops relayed copies of frames they already processed, and drops their own frames
  when they come back.
- There are no routes to go stale. Every frame floods within its budget, so when a relay walks
  out of range the next frame just uses whoever is still on the air. That is the self-healing
  behaviour.

### Using it

1. Tap **Relay Mesh** in the panel.
2. Turn on **Enable relay mesh**, pick **Maximum hops** (2 is a good start), tap **Save**.
3. The same dialog shows a live station table: each station's callsign, hops away, which relay
   carried it, and when it was last heard. It also shows counters (relayed, suppressed,
   duplicates dropped).
4. **Also relay stations running stock UV-CORE** relays untagged frames from people on the
   original plugin. Leave it off unless you need it; it relays everything those stations send.

### Airtime

Each relay re-transmits the whole frame at 1200 baud. On one channel, N relays can mean up to
N+1 transmissions per packet (suppression usually keeps it far lower). Keep hops at 1 or 2,
and keep beacon intervals long when relay is on.

### Compatibility

- Stations on stock UV-CORE still decode relayed frames, because the original decoder skips
  digipeater fields. They may process a duplicate (for example a second copy of a position).
- MeshCore traffic is not affected. The relay only runs on the UV-PRO Bluetooth Classic link.
- **Radio Silence** blocks relaying too.
- On amateur frequencies this is automatic digipeating. Follow your band plan, and on any other
  frequency follow your unit's authorization.

### Code

| File | Role |
|------|------|
| `relay/Ax25Path.java` | Reads and rewrites AX.25 digipeater paths without touching control, PID or info bytes |
| `relay/RelayMeshCore.java` | Tagging, dedupe, delay, suppression, node table. Pure Java, unit tested |
| `relay/RelayMesh.java` | Android wiring: preferences, scheduler thread, transmit via `BtConnectionManager` |
| `relay/RelayMeshDialog.java` | Settings and live status dialog |
| `bluetooth/BtConnectionManager.java` | `sendKissFrame` tags outgoing frames; the read loop asks the mesh before `PacketRouter`; new `sendRelayFrame` |

Preferences (ATAK default shared prefs): `uvpro_relay_mesh_enabled`,
`uvpro_relay_mesh_max_hops`, `uvpro_relay_mesh_relay_untagged`,
`uvpro_relay_mesh_min_delay_ms`, `uvpro_relay_mesh_max_delay_ms`.

## 2. Repeater directory

Search repeaters and push one to a channel, from inside ATAK.

### Sources

- **RepeaterBook (online, saves a copy).** Pulls a whole US state, Canadian province, Mexican
  state, or a country outside North America, then saves it on the phone.
- **Saved RepeaterBook list (off-grid).** Uses the last download for that region with no
  connection.
- **CSV file in tools/import.** A RepeaterBook CSV export (has coordinates, so distance sorting
  works) or a CHIRP CSV. Copy the file to `/sdcard/atak/tools/import/`.

- **HearHam (free, no key).** HearHam's open repeater list
  (`https://hearham.com/api/repeaters/v1`, "free to use in your application"). One worldwide
  file of about 23,000 repeaters (around 10 MB). It is saved on the phone, reused for a week and
  whenever there is no connection, and sorted by distance from your position; country and
  state do not apply. DMR colour codes ("CC1") are shown in the mode, never written as tones.

### Filters

Band (UV-PRO bands, 2 m, 70 cm, all), FM only, on-air only, open only, distance (25 to 200 km
from your position, or the map centre if you have no fix), and free text that matches
callsign, city or frequency.

### Loading a repeater

Tap a result, check the details, tap **Select**. The panel scrolls to **Channel Control** with
**Load Selected Repeater** armed. Tap the channel to program. RX, TX, and both tones are
written, the same way UV-CORE's KML repeater load works.

### RepeaterBook access (needed once)

RepeaterBook only answers approved apps. Each user needs:

1. A RepeaterBook account.
2. An approved application. Either request approval for this plugin as a distributed app at
   repeaterbook.com > API > API Access Request ("I develop or maintain a distributed app"), or
   use another app you are already approved for.
3. Your personal `rbuapp_` token for that app, from the API Apps dashboard.
4. The exact User-Agent that was approved for the app.

Enter the token and User-Agent under **Repeater Directory > API Settings**. They stay on the
phone. The client sends the token only in `X-RB-App-Token`, over HTTPS, and refuses redirects
so the token cannot be forwarded to another host. The CSV source needs no token.

The dialog shows "Data courtesy of RepeaterBook.com" with a link, as RepeaterBook requires. The
saved copy is per region and only for your own use; do not share or redistribute it.

### Code

`repeater/` package: `RepeaterBookClient` (HTTP and cache), `RepeaterParsers` (RepeaterBook
JSON, RepeaterBook CSV, CHIRP CSV), `RepeaterQuery` (filters and distance), `RegionCatalog`
(RepeaterBook `state_id` values), `RepeaterDirectoryDialog` (UI), `MiniJson`.
`UVProRadioControlManager.selectRepeater()` feeds the existing load flow.

## 3. Hold to talk

**PTT** (footer) and the round **TX** button (radio control) send the phone's microphone to the
UV-PRO while held. Talk into the phone.

- The radio transmits while audio arrives on its second Bluetooth channel (service
  `39144315-32FA-40DB-85ED-FBFEBA2D86E6`). Audio is 32 kHz mono SBC in `7E 00 ... 7E` packets, ended by
  a `7E 01 ... 7E` packet.
- Wait for **ON AIR** before talking. It shows only once the radio reports that it is transmitting.
- It stops on release, after 30 s (`uvpro_remote_ptt_max_key_seconds`, 5 to 180), when Radio Silence is
  turned on, when the radio disconnects, on any error, and when the panel closes. A watchdog
  closes the audio channel if a stop takes too long.
- Automatic level control raises quiet speech, holds loud speech below about 75% of full scale and
  leaves pauses alone, so background noise is not turned up.
- The microphone is open only while the button is held. ATAK needs microphone permission.
- Received audio is not played on the phone; listen on the radio.
- Another app using the radio's audio (for example the BTECH app) must be closed first.

The first version asked the radio to press its own PTT (GAIA `DO_PROG_FUNC`, Main PTT). A UV-PRO
refused it with status 5 on 2026-12-28. Others found that the two-byte form is accepted but never
transmits (ben-kuhn/tncd, docs/followups.md), so that command is no longer used.

Code: `radio/RemotePttController`, `audio/VoiceLevel`, `audio/SbcMonoEncoder`,
`audio/RadioAudioFramer`.

## Panel layout (console)

The UV-CORE panel is a console instead of one long scroll:

- **Header:** logo, title, link dot, CONNECT/DISCONNECT, CH, RPT, APRS (MESH when MeshCore is
  on), radio control and settings.
- **Home (net list):** channel card (A/B channel, RX/TX frequency, battery, ENC / MODE / CTRL),
  RADIOS with the TX switch (TX OFF is Radio Silence) and relay mesh, and stations heard over RF from the relay node
  table.
- **Pages with BACK:** Channel, Repeaters, APRS, MeshCore, Beacon, Log and All settings. Radio
  control is a full-panel card with channel up/down, frequency, a round hold-to-talk button and
  an RX signal bar.
- **Settings pop-up:** section cards with OFF|ON switches. Every switch drives the original
  panel control, so settings logic is unchanged. The passphrase is changed in Plugin Settings.
- **Footer:** broadcast to All Chat Rooms (through ATAK chat, so ChatBridge routes it), MSG,
  PTT, version and READY.
- **Map icon:** the UV-PRO status widget uses the radio logo (green connected, grey with a red
  dot when not).

All original view ids are kept; `ui/ConsoleController.java` switches pages and mirrors values,
and `RadioProfile` still hides sections by id. The ATAK toolbar glyph `ic_uvpro_toolbar` was
redrawn as the same radio (same resource name), which differs from the AGENTS.md rule and
needs the maintainer's OK.

## Other change

`RadioChannel.encodeTone` rounded CTCSS tones down: 146.2, 156.7 and 162.2 Hz were written
0.01 Hz low. It now uses `Math.round`.

## Tests

`bash tools/run-field-extras-tests.sh` runs 92 off-device checks with a plain JDK:

- Path parsing and rebuilding, including that stock `Ax25Frame.decode` still reads relayed
  frames.
- Relaying along a five-station line with a 2-hop limit.
- Suppression in a diamond topology, echo and duplicate drops, legacy frames, foreign APRS
  paths left alone, hop cap, and disable cancelling queued relays.
- RepeaterBook JSON and error responses, RepeaterBook and CHIRP CSV, tone normalisation,
  filters and distance.

- SBC encoder output against Google libsbc, the radio audio packets, and the voice level control.

## Field test checklist

Not yet tested on a radio. Before relying on it:

1. Three phones and three UV-PROs, all on this build, same channel. Turn relay on all three.
   Put A and C out of direct range with B in the middle. Check that A and C see each other at
   1 hop via B, and that chat works both ways.
2. Repeat with B on relay off, and confirm A and C lose each other.
3. Hold to talk: hold until ON AIR, speak, release. Confirm on a second radio that you were heard
   clearly and that TX stopped.
4. Repeater directory: load a local repeater with a tone, then check the channel on the radio
   screen (RX, TX, offset, tone).

## Credits

Benshi radio protocol knowledge from benlink (Kyle Husmann, Apache-2.0) and HTCommander (Ylian
Saint-Hilaire, Apache-2.0). RepeaterBook `state_id` values from the RepeaterBook Python client
(MIT). The SBC encoder (`audio/SbcMonoEncoder`) is a Java
port of HTCommander's, itself after Google libsbc; both are Apache-2.0 (`docs/licenses/Apache-2.0.txt`). The
audio packet format is also from benlink and HTCommander.
