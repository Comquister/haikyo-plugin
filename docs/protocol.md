# Haikyo client ↔ server protocol

Open specification, queries version 2. Any server can implement it, with or without the Haikyo plugin.

With it a server can:

- turn modules of the client off or limit them while the player is there;
- ask the client about the game, the PC, the libraries loaded in the game, and take a screenshot of the game, each
  with the player's consent;
- exchange data with a client mod that has server support;
- set the range and the moderation state of the voice chat.

**What it cannot do.** The client only informs; the server decides. A modified client can lie in every answer, and
nothing here proves otherwise. Use the answers as hints, next to your own checks on the server.

## 1. Channels

Haikyo v2.0 speaks the Minecraft 26.4.1 protocol (26.3 up to v0.1.48) and uses plugin messages (custom payload packets) in the
Configuration and Play phases. Without a `hello` from the server it plays like any other client and sends nothing
but the channel registration.

| Channel | Direction | Version | Purpose |
|---|---|---|---|
| `haikyo:control` | both | 1 | `hello` and `hello_ack`: versions, capabilities, consent |
| `haikyo:mods` | server → client | 1 | Modules the server blocks or limits |
| `haikyo:admin` | both | 2 | Queries: game, system, libraries, screenshot |
| `haikyo:voice` | server → client | 1 | Voice chat range, falloff and moderation |
| `haikyo:mod/<id>` | both | per mod | Opaque bytes of one mod |

The client announces its channels with `minecraft:register` (names separated by `0x00`) when it enters
Configuration, when it enters Play, and after a `StartConfiguration`. Send your `hello` after that.

### Versions

- The envelope of every packet has a protocol version, now `1`. The client treats a higher one as "no plugin": it
  ignores the packet and stays connected. Do the same with packets from the client.
- `hello` and `hello_ack` list the version of each channel. Use a feature only if both sides list a version that has
  it. `admin` version `1` only has the screenshot. Version `2` has all four queries.
- Ignore JSON fields, scopes, query names and module ids that you do not know.

### Capabilities

| Where | Values |
|---|---|
| `channels` | `control` 1, `mods` 1, `admin` 2, `voice` 1 |
| `queries` | `game`, `system`, `libraries`, `screenshot` |
| `consent_scopes` | `version`, `game`, `environment`, `libraries`, `screenshot` |
| `mod_channels` | `<mod id>@<version>`: `waypoints@1`, `jei@1`, `map@1`, `replay@1`, `lod@1` |

## 2. Packet envelope

All integers are big-endian. All text is UTF-8.

### Whole packet, 6-byte header

| Offset | Size | Field | Value |
|---|---|---|---|
| 0 | 2 | magic | `HK` (`0x48 0x4B`) |
| 2 | 2 | version | u16, `1` |
| 4 | 1 | flags | `0x00` |
| 5 | 1 | type | u8, packet type inside the channel |
| 6 | rest | body | JSON or binary, depending on the packet |

Example: `{"request_id":"r-1","kind":"game"}` as packet type `0x01`.

```text
48 4b 00 01 00 01  {"request_id":"r-1","kind":"game"}
```

### Fragment, 46-byte header

| Offset | Size | Field | Value |
|---|---|---|---|
| 0 | 2 | magic | `HK` |
| 2 | 2 | version | u16, `1` |
| 4 | 1 | flags | `0x01` |
| 5 | 1 | type | u8, the same in every fragment of one message |
| 6 | 4 | frag_id | u32, names the message |
| 10 | 2 | frag_idx | u16, from 0 |
| 12 | 2 | frag_total | u16, 1 to 64 |
| 14 | 32 | sha256 | SHA-256 of the whole body |
| 46 | rest | chunk | this fragment's part of the body |

### Limits

| | Bytes |
|---|---|
| One packet, client → server | 32 767 |
| One packet, server → client | 1 048 576 |
| Body after joining fragments | 2 097 152 |

To join fragments:

- accept them in any order;
- ignore a repeated fragment that is identical, and drop the message if the repeated one differs;
- keep at most 8 unfinished messages per connection, and drop old ones;
- when all have arrived, join the chunks by index and check the SHA-256.

Validate everything the client sends: sizes, text lengths, list lengths, number ranges. The client does the same
with what you send.

## 3. `haikyo:control`

JSON bodies.

### `0x01` server → client: `hello`

```json
{
  "protocol_version": 1,
  "server_role": "standalone",
  "server_id": "play.example.net",
  "plugin_version": "0.7.0",
  "require_haikyo": false,
  "require_consent": false,
  "channels": {"control": 1, "mods": 1, "admin": 2, "voice": 1},
  "mod_channels": ["waypoints@1"],
  "consent_scopes": ["game", "environment", "libraries", "screenshot"],
  "download_url": "https://haikyo.conquister.net"
}
```

| Field | Meaning |
|---|---|
| `server_role` | `standalone`, `proxy` or `backend` (a server behind a proxy). See [consent](#5-consent) |
| `server_id` | Name of the server. Keep it stable: on a standalone server it is part of the consent key |
| `plugin_version` | Version of the software that implements this protocol |
| `require_haikyo` | The server kicks players whose client does not answer |
| `require_consent` | Declining means leaving, and the consent screen says so. When absent, it follows `require_haikyo` |
| `channels` | Channels the server uses. List `admin` as `2` to use all queries |
| `mod_channels` | Mods the server supports |
| `consent_scopes` | What the server wants to ask for |
| `download_url` | Where to get the client |

### `0x02` client → server: `hello_ack`

The answer to `hello`. The client sends it again when the player answers the consent screen or revokes a consent.
Each one replaces the one before.

```json
{
  "protocol_version": 1,
  "client_version": "v2.0",
  "channel": "release",
  "channels": {"control": 1, "mods": 1, "admin": 2, "voice": 1},
  "mod_channels": ["waypoints@1"],
  "consented_scopes": ["game", "screenshot"],
  "declined_scopes": ["environment", "libraries"],
  "queries": ["game", "screenshot"]
}
```

- `queries` lists what the client answers right now: allowed by the player and possible on this system.
- `client_version` and `channel` are empty until the player allows `version` or `game`.
- A scope you asked for that is in neither list has no answer yet. While the consent screen is open for a scope, the
  client never lists it as declined, so a declined scope is always a real answer.

If you kick players who decline, wait for the scope to show up in `declined_scopes`. Reading a screen takes time.

### Proxies

A proxy and the servers behind it can each send a `hello`, and the two can arrive in any order. The client answers
each one on the same channel, so the proxy must read the client's `haikyo:control` packets **and** pass them on to the
server behind it. An answer lists the scopes of both, so accept one that answers the other side's `hello`.

### Server list ping

Optional. It lets the client show the consent screen before connecting. Add a text component to the MOTD with this
`insertion`:

```text
haikyo:v1:<base64url without padding>
```

The encoded text is:

```json
{"v":1,"role":"standalone","server_id":"play.example.net","require_haikyo":false,"require_consent":false,"scopes":["game"]}
```

`role` has the same value as `server_role` in `hello`, and the other fields match it too.

## 4. Modules

### `haikyo:mods`, `0x01` server → client: `mods_rules`

```json
{
  "rules": {
    "zoom": {"action": "limit", "params": {"max_factor": 2}, "reason": "PvP limit"},
    "command_wheel": {"action": "block", "reason": "Off in the arena"}
  }
}
```

- `action` is `allow`, `limit` or `block`.
- Every message replaces the whole list. `{"rules": {}}` frees everything.
- The key is the short id of the module's card in the client menu, in lowercase: drop `haikyo.`, `extra.`, `pvp.`,
  `own.` or `native.` from the start, then `haikyo_` if it is there. `haikyo.zoom` is `zoom` and
  `extra.haikyo_command_wheel` is `command_wheel`. The one exception is `search_mod`, which is `search`. The full id
  works too, and `block` wins if both forms are in the list. The `mods` field of the `game` query lists the ids.
- `mouse_tweaks` and `map` work the other way round: the client keeps them off on every server until a rule for
  them says `allow` or `limit`. A server that sends no rule for them, or no `mods_rules` at all, has them off.
- `block` works on every module that has a switch, except two. `pack_guard` protects the player from the server's own
  resource packs. `no_ai` turns the client's AI features off, so blocking it would turn them on.
- `params` depend on the module. `zoom` has `max_factor`, a number above 1.
- Limits: 512 rules, ids of 64 bytes, a `reason` of 200 characters, and 16 `params` per rule, each a number, a boolean
  or a text of up to 64 bytes. The client drops or cuts what goes over.
- The client saves nothing. The rule sits on top of the player's settings and goes away when the player leaves, when
  they change servers, or when you send a list without it.
- No consent is needed, since nothing leaves the client. The menu shows that the server turned the module off, and
  the reason.

### `haikyo:mod/<id>`, `0x01` both ways

The body is up to the mod. The client uses a channel only if the server listed `<id>@<version>` in `mod_channels`.

`waypoints@1` uses JSON:

| Direction | Message |
|---|---|
| client → server | `{"op":"request_sync"}` |
| server → client | `{"op":"sync","markers":[{"id":"spawn","name":"Spawn","world":"minecraft:overworld","x":0.0,"y":64.0,"z":0.0,"color":"#FF6B35"}]}` |
| server → client | `{"op":"upsert","marker":{…}}` |
| server → client | `{"op":"remove","id":"spawn"}` |
| server → client | `{"op":"clear"}` |

The messages of `jei@1`, `map@1`, `replay@1` and `lod@1` are not part of this document. The source of this plugin
implements them.

## 5. Consent

| Scope | Allows | Shown to the player as |
|---|---|---|
| `version` | `client_version` and `channel` in `hello_ack` | Client version |
| `game` | the `game` query, `client_version` and `channel` | Version, modules, options, packs and shaders |
| `environment` | the `system` query | PC parts and an identifier |
| `libraries` | the `libraries` query | Libraries loaded in the game |
| `screenshot` | the `screenshot` query | Screenshots of the game |

- The client sends none of this before the player answers. A server cannot skip the screen.
- The player can revoke an answer in the Haikyo menu at any time.
- The answer is saved per network. With role `standalone`, the key is the address the player connected to plus
  `server_id`. With role `proxy` or `backend`, the key is the connected address alone, so one answer covers the proxy
  and every server behind it.
- When the player changes servers behind a proxy, only the answer given to the proxy stays. One given to a `standalone`
  server behind it ends there.
- If a server asks for a new scope later, the screen comes back with only what is missing.
- The buttons of the screen take a second to answer after it opens or changes, so a click meant for the game is not an
  answer.
- One connection can open the screen 3 times per minute. After that, new requests count as declined.

## 6. Queries: `haikyo:admin`

### `0x01` server → client: `admin_request`

```json
{"request_id": "r-1", "kind": "game"}
{"request_id": "r-2", "kind": "system", "hwid_salt": "your-server-salt"}
{"request_id": "r-3", "kind": "libraries"}
{"request_id": "r-4", "kind": "screenshot", "max_width": 1280, "max_height": 720, "jpeg_quality": 75, "max_bytes": 1048576}
```

One object per packet. `request_id` has 1 to 64 bytes and comes back in the answer. Make it hard to guess, and accept
an answer only if the player, the id and the kind match a question that is still open.

### `0x05` client → server: `query_response`

Answers `game`, `system`, `libraries` and any unknown `kind`.

```json
{"request_id": "r-1", "kind": "game", "status": "ok", "data": {}}
```

| `status` | Meaning |
|---|---|
| `ok` | `data` has the answer. It is only present here |
| `consent_declined` | The player did not allow it |
| `rate_limited` | Asked too soon, or the last library read is still running |
| `unsupported` | Unknown kind, or not possible on this system |
| `failed` | The client could not read it |

Without consent the answer is always `consent_declined`, even for a kind this system can't answer.

A field missing from `data` means the client does not know the value. It is not a reason to refuse the answer.

The client answers each kind at most once every 5 seconds, and a screenshot at most once every 10 seconds. Set a
timeout on your side: a client may never answer.

#### `game`

```json
{
  "version": "v2.0", "channel": "release", "minecraft": "26.4.1", "language": "pt_br", "fps": 144,
  "mods": {"zoom": {"enabled": true, "blocked": false, "params": {"max_factor": 4}}},
  "options": {"render_distance": 16, "fov": 90, "gui_scale": 3, "sensitivity": 0.5},
  "keybinds": {"key.forward": "key.keyboard.w"},
  "resource_packs": ["vanilla", "file/faithful.zip"],
  "shader": {"enabled": true, "pack": "complementary.zip"}
}
```

- `enabled` is the state in effect. `blocked` says whether this server turned the module off.
- `options` is a closed list. Free text, macros, accounts and saved servers are never in it.
- Resource packs are information. They are not a reason to suspect a player: the client already stops x-ray textures
  in every pack.

#### `system`

```json
{
  "os": "windows", "os_version": "Windows 11", "arch": "x86_64", "cpu": "AMD Ryzen 7 7800X3D",
  "cores": 8, "threads": 16, "ram_gb": 32, "storage": "nvme", "form": "desktop",
  "gpu": "NVIDIA GeForce RTX 4070", "display": "1920x1080", "hwid": "<64 hex digits>"
}
```

The client makes `hwid` like this:

```text
hwid    = lowercase hex of SHA-256("haikyo-hwid-v2\n" + address + "\n" + hwid_salt + "\n" + parts)
address = what the player typed, lowercase, no final dot, with ":25565" when there is no port
parts   = "os=…|arch=…|cpu=…|cores=…|ram=…|gpu=…|storage=…", lowercase
```

- The server only sends its salt. Changing the salt changes every id.
- Two servers cannot get the same `hwid`, even with the same salt, because the address is part of it.
- It does not identify a person. PCs with the same parts give the same value, and joining through another address
  gives another value. Do not ban on it alone.
- It has no serial number, machine name or user name.

#### `libraries`

```json
{
  "platform": "windows", "truncated": false,
  "libraries": [
    {"name": "ntdll.dll", "version": "10.0.26300.1", "sha256": "<64 hex digits>", "signature": "valid",
     "signer": "Microsoft Windows", "location": "system"}
  ]
}
```

- Only the libraries of the game's own process, and the executable. Never another process.
- `name` is lowercase. `version` comes from the file and may be missing.
- `signature` is one of:
  - `valid`: signed by a trusted certificate. Only here the client sends `signer`.
  - `invalid`: the file changed after it was signed, or the certificate was refused or revoked.
  - `unsigned`: no signature.
  - `unknown`: signed, but this PC could not confirm the certificate without the internet.
- `location`: `system`, `game` or `other`. The path is never sent.
- `sha256` is empty when the client could not read the file.
- Up to 1024 items. `truncated` says the list was cut.
- Windows only. Other systems answer `unsupported`.
- Overlays, drivers and antivirus programs load libraries too. An unknown name is not proof of anything.

### `0x04` client → server: `admin_screenshot_response`

Binary, usually in fragments. `str` is a u16 length followed by UTF-8 bytes.

| Field | Type | Value |
|---|---|---|
| `request_id` | str | |
| `status` | u8 | 0 ok, 1 consent declined, 2 rate limited, 3 capture failed |
| `error` | str | empty when `status` is 0 |
| `width` | u16 | 0 on error |
| `height` | u16 | 0 on error |
| `mime_type` | str | `image/jpeg`, empty on error |
| `image_len` | u32 | up to 1 048 576 |
| `image` | bytes | `image_len` bytes |

- The image is one frame from the game's renderer. It never shows the desktop or another window.
- Up to 1920x1080 and 1 MiB, whatever you ask for.
- Every screenshot shows a notice on the player's screen, and the server cannot turn it off. The other queries show
  one the first time each kind is asked in a connection.

## 7. `haikyo:voice`

### `0x01` server → client: `voice_config`

For servers with Simple Voice Chat. The audio stays on that mod's own transport.

```json
{
  "mode": "svc",
  "max_distance": 48.0,
  "whisper_distance": 16.0,
  "falloff_mode": "natural",
  "falloff_factor": 1.0,
  "allow_groups": true,
  "recording_allowed": false,
  "muted": false,
  "force_muted": false,
  "mute_until": 0,
  "mute_reason": null,
  "admin_voice_active": false
}
```

- `mode`: `svc` or `off`.
- `falloff_mode`: `natural`, `linear`, `inverse`, `exponential`, or `null` to keep the player's choice.
- A field with `null` keeps the player's own setting. The others apply on top of it, and the menu says the server set
  them.
- `mute_until` is in Unix seconds, 0 when there is no end.

## 8. Never sent

Accounts, tokens, saved addresses, the server list, macros, typed text, and file paths.

## 9. Older versions

| Client | Server | Result |
|---|---|---|
| up to v0.1.48 | this version | Plays normally. It lists `admin` as `1` and has no `queries`, so only the screenshot works |
| this version | plugin up to 0.6.2 | Plays normally, and that plugin never counts it as attested. The screenshot needs `screenshot` in that plugin's `consent-scopes`; `/haikyo info` and `/haikyo hwid` get no answer. With `require-haikyo` on, or for a player in `requires-haikyo.json`, that plugin kicks it after `attestation-timeout-seconds` |

Retired, never to be reused:

- channels `haikyo:attest`, `haikyo:ac` and `haikyo:link`;
- `haikyo:admin` packet types `0x02` and `0x03`, and the kinds `info` and `hwid`;
- scopes `integrity`, `inputs`, `gameplay_inputs` and `mods`, which the client ignores.

## 10. A minimal server

1. Register the channels `haikyo:control` and `haikyo:admin`, and `haikyo:mods` if you want to block modules.
2. When a player has registered `haikyo:control`, send `hello`. No answer after some seconds means the player does not
   use Haikyo.
3. Read every `hello_ack` and keep the last one.
4. To ask something, check that it is in `queries` and send an `admin_request` with a new `request_id`.
5. Join the fragments, check the sizes, and match the answer to your question.

Test vectors, with every packet above as bytes, are in
[`protocol_vectors_v2.json`](../haikyo-core/src/test/resources/protocol_vectors_v2.json). The client and this plugin
test against the same file.
