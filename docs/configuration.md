# Configuration Reference (`config.yml`)

This file documents all configuration keys supported by `haikyo-paper` (Paper & Folia), `haikyo-velocity` (Velocity), and `haikyo-fabric` (Fabric). PumpkinMC uses another file, see [PumpkinMC](#pumpkinmc-configtoml).

**Automatic updates.** On startup and on `/haikyo reload`, keys added in a newer plugin version are inserted into your existing `config.yml` with their comments, next to their siblings. Your values, comments and order are kept. Entries you removed from `mods.rules`, `mods.tiers` and `mods.worlds` are not brought back. The previous file is saved as `config.yml.bak`, and the console lists what changed.

### Coming from 0.6

The first start of 0.7 rewrites the old file (and keeps the backup):

- `attestation`, `link`, `anticheat`, `server-address` and `permissions.on-attested` are removed.
- `attestation-timeout-seconds` becomes `handshake-timeout-seconds`, with your value.
- `integrity`, `inputs`, `gameplay_inputs` and `mods` leave `consent-scopes`. The other scopes stay, and no new one is added. A server with the old default list ends up asking only for `version`: add `game`, `environment`, `libraries` or `screenshot` to use the queries.
- `require-consent` is added with the value of `require-haikyo`.

By hand: `requires-haikyo.json` is no longer read, so you can delete it. Update the proxy and the servers behind it together. A 0.6 proxy keeps the client's answer to itself, so a 0.7 server behind it with `require-haikyo` would kick everyone.

## General

| Key | Type | Default | Description |
|---|---|---|---|
| `language` | string | `en_us` | Default language for console logs and fallback messages (`en_us`, `pt_br`, `es_es`). Players see messages in their own client locale when supported. |
| `role` | string | `auto` | `auto`, `standalone`, `backend`, or `proxy`. With `auto`, Paper/Folia is `backend` when `config/paper-global.yml` or `spigot.yml` has proxy forwarding on, and `standalone` otherwise. Velocity is always `proxy`. Fabric cannot tell: set `backend` by hand when it is behind a proxy. |
| `server-id` | string | `"haikyo-server"` | Name of the server, sent to clients. On a standalone server the player's consent is saved per address and `server-id`, so do not change it later. |
| `download-url` | string | `"https://haikyo.conquister.net"` | Link in the `require-haikyo` kick message. |
| `require-haikyo` | boolean | `false` | Kicks players whose client does not answer the handshake within `handshake-timeout-seconds`. It is not proof: a modified client can answer too. |
| `require-consent` | boolean | `false` | Kicks Haikyo players who decline one of the requested scopes. Players still reading the consent screen are never kicked. When the key is missing, it follows `require-haikyo`. |
| `handshake-timeout-seconds` | int | `15` | How long a client has to answer the handshake (at least 3). |
| `consent-scopes` | list | `[game, environment, libraries, screenshot]` | What the server asks the player to share, see below. `[]` asks for nothing. |

### Consent scopes

| Scope | Lets the server see | Used by |
|---|---|---|
| `version` | Client version | `/haikyo status` |
| `game` | Client version, modules, options, key binds, packs and shaders | `/haikyo info` |
| `environment` | PC parts and a hardware id made only for this server | `/haikyo info`, `/haikyo hwid` |
| `libraries` | Libraries loaded in the game process (Windows) | `/haikyo dlls` |
| `screenshot` | One frame of the game, with a notice to the player | `/haikyo screenshot` |

The player accepts or declines, and can change the answer in the client menu. A scope that no enabled query uses is not requested. Players who are online see new scopes the next time they join.

**Networks.** A proxy and the servers behind it are one network, with one answer from the player. List in the proxy's `consent-scopes` everything the servers behind it ask for, so the player sees one screen instead of two.

## Mod Rules (`mods.*`)

```yaml
mods:
  rules:
    zoom:
      action: limit          # allow | limit | block
      params:
        max_factor: 2.0      # arbitrary mod-declared parameters
      reason: "PvP zoom cap"
    map:
      action: block
      reason: "Disabled on this server"
  waypoints:
    enabled: true
    markers:
      - id: spawn
        name: Spawn
        world: minecraft:overworld
        x: 0.0
        y: 64.0
        z: 0.0
        color: "#FF6B35"
```

The client applies the rules while the player is on this server, on top of their own settings, and saves nothing. The menu shows that the server turned the module off, with the `reason`. The key is the id of the module in the client menu, without prefix (`zoom` for `haikyo.zoom`); the full id works too. A modified client can ignore the rules.

Other plugins can block a module for one player at runtime, see [api.md](api.md).

### Per-player effective rules (mods v2)

`mods.rules` is the base. Each player receives **effective** rules computed in this order:

1. `mods.rules` (base);
2. `mods.worlds.<world>` — per-world override (Bukkit world name such as `world_pvp`, or a dimension key such as `minecraft:the_nether`);
3. `mods.tiers[]` — permission tiers in order; every matching tier is applied and the **last match wins field by field** (only the fields/params it lists);
4. `map.fair_play: true` expands to `cave_mode`, `radar_players`, `radar_mobs` and `nether_roof` = `false`.

An override that changes `action` without a `reason` clears the old reason; a final `block` carries no params.
Rules are re-sent (only when they actually change) on join, LuckPerms permission recalculation, world change,
`/haikyo reload`, and every 15 s as a fallback for permission plugins without events. `/haikyo rules <player>`
shows a player's effective rules.

Tier permissions are declared with `default: false`, so operators do not get them implicitly.

```yaml
mods:
  rules:
    jei:    { action: allow, params: { cheat: creative } }
    map:    { action: allow, params: { cave_mode: true } }
    replay: { action: allow, params: { voice: all, notify: true } }
    lod:    { action: allow, params: { server: false, max_distance: 256 } }
  tiers:
    - permission: haikyo.tier.vip
      rules:
        lod: { params: { server: true, server_radius: 256, server_rate_kbps: 2048 } }
    - permission: haikyo.admin
      rules:
        jei: { params: { cheat: server, admin_tools: true } }
        map: { params: { teleport: server } }
  worlds:            # applied before the tiers
    world_pvp:
      map: { params: { fair_play: true } }
      replay: { action: block, reason: "No recording in the arena" }
```

### JEI endpoint (`mods.jei`, `haikyo:mod/jei`, `jei@1`)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Offer the endpoint (behaviour is still gated by the `jei` rule). |
| `max_give_cap` | `2304` | Hard cap per `give`, whatever the rule's `max_give` says. |
| `max_enchant_level` | `10` | Highest enchantment level accepted in a `give`. |
| `admin_actions` | `[time, weather, gamemode, heal, tp_spawn, clear_inventory]` | Admin tab buttons; each needs `haikyo.jei.admin.<action>` and `admin_tools: true`. |
| `info` | `[]` | `{item, lines}` "server info" pages. |
| `recipes` | `[]` | Custom recipes (same JSON as the `recipes` message). |
| `messages_per_second` | `8` | Per-player rate limit. |

`give` requires `jei.cheat: server` and `haikyo.jei.give`. The item id must be `namespace:path`; only the
`custom_name`/`item_name`, `lore`, `enchantments`, `unbreakable` and `damage` components are applied (others are ignored and logged).

### Map endpoint (`mods.map`, `haikyo:mod/map`, `map@1`)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Offer the endpoint (`waypoints@1` keeps working independently). |
| `markers` / `areas` | `[]` | Server markers `{id, name, world, x, y, z, color, icon?, folder?}` and areas `{id, name, world, color, fill, points: [[x, z], ...]}`. |
| `teleport.cooldown_seconds` | `30` | Cooldown between map teleports (needs `map.teleport: server` + `haikyo.map.teleport`). |
| `teleport.cost_levels` | `0` | XP levels charged per teleport (creative is free). |
| `drawings.max_per_player` / `max_per_world` / `max_bytes` | `64` / `256` / `4096` | Shared drawing limits (`share_drawings: true`). Only the author or `haikyo.map.drawings.moderate` may edit/erase. Stored in `map/drawings/<world>.json`. |
| `pings.scope` / `pings.range` | `team` / `0` | `team` (scoreboard team), `world` or `off`; range in blocks (0 = unlimited). |
| `share.enabled` / `share.range` | `true` / `0` | Chat share with a clickable **[Add]** button (`/haikyo map accept <id>`, valid 10 min). |
| `messages_per_second` | `10` | Per-player rate limit. |

Markers/areas added with `/haikyo map` are persisted in `map/markers.json` / `map/areas.json`.

### Replay endpoint (`mods.replay`, `haikyo:mod/replay`, `replay@1`)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Offer the endpoint. |
| `notify_scope` / `notify_radius` | `nearby` / `64` | Who is told when someone with `notify: true` starts/stops recording (`nearby` or `all`). |
| `log` | `true` | Log recording start/stop. |
| `markers` | `{kills: true, deaths: true, advancements: false}` | Timeline markers sent to the involved recording players. |

A recording that is blocked (rule, `record: false`, `worlds` list) or longer than `max_minutes` is stopped with
`stop`. `/haikyo replay optout` is persisted in `replay-optout.json` and broadcast to recorders as `opt_out`.

### Server-side LOD (`mods.lod`, `haikyo:mod/lod`, `lod@1`, Paper/Folia only)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Offer the endpoint; only players whose effective `lod` rule has `server: true` are served. |
| `server` | `false` | Server-wide switch for sending sections (surface only: nothing underground is ever sent). Live: `/haikyo lod on\|off\|state`. Players also need `server: true` in their rule, which the permission node `haikyo.lod.sync` (default op) grants. |
| `pregenerate` / `pregenerate_radius` | `false` / `512` | Voxelize already generated chunks around spawn at startup (radius in chunks). |
| `threads` | `2` | Voxelizer threads (restart to change). |
| `levels` | `5` | Detail levels offered (level 0 = 32^3 blocks per section). |
| `memory_cache_mb` | `64` | In-memory LRU in front of the disk cache `plugins/Haikyo/lod/<world>/`. |
| `max_chunk_loads` | `8` | Chunk loads in flight (`getChunkAtAsync(x, z, false)`: never generates terrain). |
| `max_queue_per_player` / `max_inflight_per_player` / `max_pending` | `4096` / `8` / `4096` | Back-pressure; overflow replies `busy {retry_ms}`. |
| `busy_retry_ms` | `2000` | `retry_ms` sent with `busy`. |
| `invalidate_seconds` | `5` | Block changes are re-voxelized and announced with `have` at this interval. |

Bandwidth is a per-player token bucket of `server_rate_kbps` (rule param); `want` entries farther than
`server_radius` chunks are dropped. Blocks use the exact `0xB1` format of the client spec (FNV-1a 64 hash, zlib),
verified bit-exact against the Rust client test vector.

### World screens (`mods.screen`, `haikyo:mod/screen`, `screen@1`, Paper/Folia only)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `false` | Offer the endpoint. No `/telao` command: the client key drives everything. |
| `place` | `off` | Who may place in worlds not listed in `worlds`: `off`, `admin`, `vip_claim` (needs `haikyo.screen.place` and a land-claim integration) or `vip_world` (needs `haikyo.screen.place`, anywhere in the world). |
| `worlds` | `{}` | Per-world `place` (`lobby: admin`, `world: vip_claim`; world name or `minecraft:<name>`). |
| `max_per_player` / `max_w` / `max_h` | `4` / `16` / `9` | Screens per player and largest size in blocks. |
| `range` | `48` | Blocks within which the client opens a screen's page (also the reach of relayed input). |
| `domains` | `[]` | Accepted domains (suffix match); empty = any public `http`/`https` address. Localhost, `*.local`, private/loopback/link-local IP literals and URLs with credentials are always refused. |

The per-player `screen` rule the client receives (`place`, `max_per_player`, `max_w`, `max_h`, `range`, `domains`, `max_active`, `admin`)
is built from this section: `place` is resolved for the player's world and permissions (`haikyo.screen.admin` always
gets `admin`; `vip_*` without `haikyo.screen.place` becomes `off`). An explicit `mods.rules.screen` / `mods.worlds` /
`mods.tiers` entry still overrides these params, and `action: block` hides the feature. Screens are stored in
`screens.json` (rewritten on every change). Without a claim plugin hooked into `PaperModPlatform#setClaimProvider`,
`vip_claim` answers "no claim integration on this server". Protocol: `docs/servidor-telao.md` in the client repository.

Zoom and typing. Every screen has a `scale` (25 to 300, default 100, in percent): `place` and `edit` accept it, anything else
is refused with `bad_scale`, and editing it does not restart the video. A `screens.json` without the field reads as 100 and
an out-of-range value is clamped. On private screens the owner (or an admin) may send `input` of kind `text` (up to 64
characters, no control characters) and `key` (only `Backspace Enter Tab Delete Escape ArrowLeft ArrowRight ArrowUp
ArrowDown Home End PageUp PageDown`); both are limited to 8 per second per player (burst 16) on top of the 20 events per
second of all input. `scroll` may carry `x` and `y` (0..1).

| Key | Default | Meaning |
|---|---|---|
| `max_active` | `2` | Pages a client keeps open at once (`1..4`). Sent in the per-player `screen` rule as `max_active`. |
| `max_per_world` | `64` | Most screens in one world, public ones included, for everyone (admins too). |
| `public.max_per_world` | `16` | Most public screens in one world. |
| `public.reach` | `16` | Blocks within which a player may take control of a public screen. Control is released beyond `reach + 8`. |
| `public.idle_seconds` | `120` | Seconds without a click, scroll, address change or edit from the controller before the control is released. |
| `public.max_control_seconds` | `600` | Longest a player keeps the control. |
| `public.home_after_seconds` | `300` | A public screen without a controller for this long goes back to its `home` page (restarting the video, like an address edit). |
| `public.use_default` | `true` | `true`: every player may take control. `false`: only players with `haikyo.screen.public.use`. |
| `public.domains` | `[]` | Domains every public screen obeys on top of its own list (suffix match); empty = no extra limit. |

Public screens. A player with `haikyo.screen.public.admin` (or `haikyo.screen.admin`) sends `place` with `public: true` and,
optionally, `home` (start page) and `domains` (this screen's own list); `can_place_result` carries `public_ok` for them. They
are fixed in place, do not count against `max_per_player`, and are stored with `public`, `home` and `domains` in
`screens.json` (the controller lives in memory only). A nearby player sends `claim` and gets `claim_result` (`in_use` when
someone else controls it; a public admin may take it over) and later `release`. The controller may `edit` only `url` and
`scale` (the address is checked against the screen's `domains`, `public.domains` and the usual URL rules; an empty list
means any public site) and send `click`, `scroll` and `nav` input. `text` and `key` input is always dropped on public
screens, from everyone: nothing typed is relayed. `tick()` (once a second) releases the control when the controller left,
went offline or changed world, is beyond `reach + 8` blocks, has been idle for `idle_seconds` or has held it for
`max_control_seconds`. Every change reaches the clients as `screen_update` with `controller` and `controller_name`.

## Queries and admin tools (`admin.*`)

| Key | Type | Default | Description |
|---|---|---|---|
| `admin.enabled` | boolean | `true` | When `false`, the server never queries clients and does not ask for the scopes those queries need. |
| `admin.hwid-salt` | string | `""` | Salt the client mixes into its hardware id (`server-id` when empty). Changing it changes every id. |
| `admin.audit-retention-days` | int | `30` | Days to keep `audit.log` lines and the files of `/haikyo dlls` (`libraries/`). The log says who asked, about whom and when, never the answer. |
| `admin.screenshot.enabled` | boolean | `true` | When `false`, screenshots are off and the `screenshot` scope is not requested. |
| `admin.screenshot.delivery` | string | `file` | `file` (saved in `screens/`), `builtin` (embedded HTTP server) or `upload`. |
| `admin.screenshot.ttl-seconds` | int | `3600` | Time until the file or link is deleted. |
| `admin.screenshot.max-width` / `max-height` | int | `1280` / `720` | Largest size asked for, up to `1920` / `1080`. |
| `admin.screenshot.jpeg-quality` | int | `75` | JPEG quality (`20..95`). |
| `admin.screenshot.max-bytes` | int | `1048576` | Largest JPEG, up to 1 MiB. |
| `admin.screenshot.builtin.bind-host` / `port` | string / int | `"0.0.0.0"` / `8765` | Address of the embedded HTTP server, which serves `/haikyo/s/<128-bit-token>`. |
| `admin.screenshot.builtin.public-url` | string | `""` | Public base URL (e.g. `https://screens.example.com:8765`). When empty, `builtin` falls back to `file`. |
| `admin.screenshot.upload.url` / `auth-header` | string | `""` | Your own HTTP `PUT` endpoint (`{token}` is replaced) and an optional `Authorization` header. |

The client limits how often it answers: each kind every 5 seconds, screenshots every 10. A query with no answer ends after 30 seconds.

## Voice Chat (`voice.*`, Mode A — Simple Voice Chat)

| Key | Type | Default | Description |
|---|---|---|---|
| `voice.mode` | string | `auto` | `auto` (enables Mode A if Simple Voice Chat is installed), `svc`, or `off`. |
| `voice.max-distance` | double | `48.0` | Server-enforced normal voice range in blocks. |
| `voice.whisper-distance` | double | `16.0` | Server-enforced whisper voice range in blocks. |
| `voice.falloff-mode` | string | `natural` | Attenuation curve sent to Haikyo clients (`natural`, `linear`, `inverse`, `exponential`). |
| `voice.falloff-factor` | double | `1.0` | Attenuation multiplier. |
| `voice.allow-groups` | boolean | `true` | Whether players may join SVC groups (enforced via `JoinGroupEvent`). |
| `voice.recording-allowed` | boolean | `false` | Recording is disabled by default; this plugin never records audio. |

## Dynamic Permissions (`permissions.*`) & LuckPerms Contexts

| Key | Type | Default | Description |
|---|---|---|---|
| `permissions.on-haikyo` | list | `[]` | Permission nodes granted dynamically on Paper/Folia while the player is connected with Haikyo Client (works even without LuckPerms). |

When **LuckPerms** is installed on Paper, Folia, Velocity, or Fabric, Haikyo also registers dynamic contexts (`haikyo-client`, `haikyo-channel`). See [docs/api.md](api.md) for usage examples.

## PumpkinMC (`config.toml`)

`haikyo-pumpkin` has its own, smaller file: `plugins/data/haikyo-pumpkin/config.toml`. It is created on the first start. Changes need a server restart; there is no `/haikyo reload`. With an unknown key or scope, the plugin does not load and the console says why. The plugin only speaks Brazilian Portuguese; the two kick messages can be changed here.

**Allow `fs.write.data` first.** The Wasm plugin keeps its config, `audit.log` and screenshots in that folder, so it asks for this permission. Pumpkin asks in the console on the first start. Without an interactive console it denies the permission and the plugin does not load. To allow it beforehand, add this to `pumpkin.toml`:

```toml
[plugins.overrides.haikyo-pumpkin]
allowed_permissions = ["fs.write.data"]
```

| Key | Default | Description |
|---|---|---|
| `server_role` | `"standalone"` | `standalone`, `proxy` or `backend` (behind a proxy with the Haikyo plugin). There is no `auto`. |
| `server_id` | `"pumpkin-server"` | Name of the server, sent to clients. The player's consent is saved with it, so do not change it later. |
| `require_haikyo` | `false` | Kicks players whose client does not answer the handshake in time. Bedrock players cannot answer it, so they are kicked too. |
| `hello_timeout_secs` | `15` | How long a client has to answer the handshake (at least 3). |
| `kick_message` | text | Message of the `require_haikyo` kick. |
| `require_consent` | `false` | Kicks Haikyo players who decline one of the `consent_scopes`. Players still reading the consent screen are not kicked. |
| `consent_kick_message` | text | Message of the `require_consent` kick. |
| `consent_scopes` | `["game", "environment", "libraries", "screenshot"]` | What the server asks the player to share. Same [scopes](#consent-scopes) as above. |
| `hwid_salt` | `""` | Salt for the hardware id (`server_id` when empty). Changing it changes every id. |
| `query_timeout_secs` | `30` | How long to wait for an answer (1 to 300). |
| `screenshot_ttl_secs` | `3600` | Time until a screenshot is deleted. |
| `[rules.<id>]` | none | Module rules, with `action`, `params` and `reason`, as in [`mods.rules`](#mod-rules-mods). The same for every player. |

```toml
[rules.zoom]
action = "limit"
params = { max_factor = 2.0 }
reason = "PvP zoom cap"
```

Screenshots are saved only as files, in `plugins/data/haikyo-pumpkin/screens/`. There is no link or upload. `audit.log` is in `plugins/data/haikyo-pumpkin/` and is never trimmed.
